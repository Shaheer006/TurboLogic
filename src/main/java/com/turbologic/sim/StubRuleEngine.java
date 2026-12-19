package com.turbologic.sim;

import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioMessageRecord;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.RuleEngine;
import com.turbologic.shared.SyntaxDiagnostic;
import com.turbologic.shared.TurboEvaluationException;
import com.turbologic.shared.VetoedActionRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Independent Track B stub implementation of {@link RuleEngine} enforcing the exact 3-step
 * SAFETY-before-STRATEGY evaluation and veto conflict semantics for the 15 FIA 2026 rules
 * defined in {@code rules/f1_strategy.turbo}.
 *
 * <p>Allows Track B's Silverstone simulator, concurrent worker pool, Gemini layer, and Pit-Wall
 * UI to run end-to-end independently prior to integrating Track A's ANTLR4 {@code TurboDSLEngine}.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * The active ruleset source text and loaded rule count are guarded by a {@link ReentrantReadWriteLock};
 * all built-in rule definitions are immutable, and every {@link #evaluate(Map)} call uses purely
 * stack-confined local collections.
 */
public final class StubRuleEngine implements RuleEngine {

    private static final Path DEFAULT_RULES_PATH = Path.of("rules", "f1_strategy.turbo");
    private static final int BUILTIN_RULE_COUNT = 15;
    private static final Pattern RULE_HEADER_PATTERN = Pattern.compile(
            "^RULE\\s+\"([^\"]+)\"\\s+TYPE\\s+(SAFETY|STRATEGY)\\s+PRIORITY\\s+(\\d+)\\s*:$");

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final List<RuleSpec> rules;
    private String currentRulesSource;
    private int loadedRuleCount;

    /**
     * Constructs a {@code StubRuleEngine} loaded with the canonical 15 FIA 2026 rules and,
     * if available on disk, the source text of {@code rules/f1_strategy.turbo}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getLoadedRuleCount() == 15} and
     * {@code getCurrentRulesSource()} is non-null and non-empty.
     */
    public StubRuleEngine() {
        this.rules = List.copyOf(buildCanonicalRules());
        this.currentRulesSource = loadDefaultRulesSource();
        this.loadedRuleCount = BUILTIN_RULE_COUNT;
    }

    /**
     * Evaluates all 15 FIA 2026 rules against {@code telemetrySnapshot} using strict 3-step
     * SAFETY-before-STRATEGY semantics:
     * <ol>
     *   <li>Match all {@code WHEN} predicates and split into {@code SAFETY} and {@code STRATEGY}
     *       groups ordered by descending {@code PRIORITY}.</li>
     *   <li>Execute all matched {@code SAFETY} rules first, collecting active veto tokens
     *       ({@code PIT_CALL}, {@code PUSH_MODE}, {@code BOOST_MODE}).</li>
     *   <li>Execute matched {@code STRATEGY} rules against the active veto set: block conflicting
     *       {@code PROPOSE_PIT} / {@code SET_MODE} actions into {@code vetoedActions}, silence any
     *       conflicting {@code RADIO} line from a vetoed strategy rule, and execute remaining
     *       non-conflicting actions (such as {@code HOLD_POSITION}).</li>
     * </ol>
     *
     * <p><b>Preconditions:</b> {@code telemetrySnapshot} is non-null and conforms to the canonical
     * 26-field flat telemetry schema and 4 mandatory physical bounds.
     * <p><b>Postconditions:</b> Returns a non-null immutable {@link EvaluationReport} without
     * mutating {@code telemetrySnapshot}.
     *
     * @param telemetrySnapshot flat dotted telemetry map for one car lap
     * @return immutable {@link EvaluationReport} detailing safety/strategy matches, vetoes, actions, and radio
     * @throws IllegalArgumentException if {@code telemetrySnapshot} is null or violates physical bounds
     * @throws TurboEvaluationException if any canonical telemetry path is missing
     */
    @Override
    public EvaluationReport evaluate(Map<String, Object> telemetrySnapshot) throws TurboEvaluationException {
        TelemetrySchema.validateSnapshot(telemetrySnapshot);
        Map<String, Object> frozen = Map.copyOf(telemetrySnapshot);

        // Step 1: Match all rules and partition into SAFETY and STRATEGY sorted by descending PRIORITY
        List<RuleSpec> matchedSafety = new ArrayList<>();
        List<RuleSpec> matchedStrategy = new ArrayList<>();
        for (RuleSpec rule : rules) {
            if (rule.condition.test(frozen)) {
                if ("SAFETY".equals(rule.type)) {
                    matchedSafety.add(rule);
                } else {
                    matchedStrategy.add(rule);
                }
            }
        }
        Comparator<RuleSpec> byDescendingPriority = Comparator.comparingInt((RuleSpec r) -> r.priority).reversed();
        matchedSafety.sort(byDescendingPriority);
        matchedStrategy.sort(byDescendingPriority);

        List<String> triggeredSafetyNames = new ArrayList<>();
        List<String> triggeredStrategyNames = new ArrayList<>();
        Set<String> activeVetoes = new LinkedHashSet<>();
        List<ActionRecord> executedActions = new ArrayList<>();
        List<VetoedActionRecord> vetoedActions = new ArrayList<>();
        List<RadioMessageRecord> radioMessages = new ArrayList<>();

        // Step 2: Execute SAFETY rules first and register active vetoes
        for (RuleSpec safetyRule : matchedSafety) {
            triggeredSafetyNames.add(safetyRule.name);
            for (ActionSpec action : safetyRule.actions) {
                if ("VETO".equals(action.actionType) && !action.arguments.isEmpty()) {
                    activeVetoes.add(action.arguments.get(0));
                }
                executedActions.add(new ActionRecord(
                        safetyRule.name, safetyRule.type, safetyRule.priority, action.actionType, action.arguments));
                if ("RADIO".equals(action.actionType) && !action.arguments.isEmpty()) {
                    radioMessages.add(new RadioMessageRecord(
                            safetyRule.type, safetyRule.priority, safetyRule.name, action.arguments.get(0)));
                }
            }
        }

        // Step 3: Execute STRATEGY rules against active veto set
        for (RuleSpec strategyRule : matchedStrategy) {
            triggeredStrategyNames.add(strategyRule.name);
            boolean ruleHadVetoedAction = false;
            List<ActionSpec> pendingRadios = new ArrayList<>();

            for (ActionSpec action : strategyRule.actions) {
                if ("RADIO".equals(action.actionType)) {
                    pendingRadios.add(action);
                    continue;
                }
                String blockingVeto = findBlockingVeto(action, activeVetoes);
                if (blockingVeto != null) {
                    ruleHadVetoedAction = true;
                    vetoedActions.add(new VetoedActionRecord(
                            strategyRule.name, action.actionType, action.arguments, blockingVeto));
                } else {
                    executedActions.add(new ActionRecord(
                            strategyRule.name,
                            strategyRule.type,
                            strategyRule.priority,
                            action.actionType,
                            action.arguments));
                }
            }

            // Silence conflicting RADIO calls from any strategy rule that suffered a veto
            if (!ruleHadVetoedAction) {
                for (ActionSpec radioAction : pendingRadios) {
                    executedActions.add(new ActionRecord(
                            strategyRule.name,
                            strategyRule.type,
                            strategyRule.priority,
                            radioAction.actionType,
                            radioAction.arguments));
                    if (!radioAction.arguments.isEmpty()) {
                        radioMessages.add(new RadioMessageRecord(
                                strategyRule.type,
                                strategyRule.priority,
                                strategyRule.name,
                                radioAction.arguments.get(0)));
                    }
                }
            }
        }

        return new EvaluationReport(
                triggeredSafetyNames,
                triggeredStrategyNames,
                List.copyOf(activeVetoes),
                executedActions,
                vetoedActions,
                radioMessages
        );
    }

    /**
     * Validates structural TurboDSL rule syntax and hot-swaps the stored rules source text
     * if valid; preserves the previous valid source and returns structured diagnostics on failure.
     *
     * <p><b>Preconditions:</b> {@code dslSourceText != null}.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>If valid, updates {@link #getCurrentRulesSource()} and {@link #getLoadedRuleCount()}
     *       and returns {@code ReloadResult(true, newCount, [])}.</li>
     *   <li>If invalid, leaves active source and count unchanged and returns
     *       {@code ReloadResult(false, previousCount, nonEmptyDiagnostics)}.</li>
     * </ul>
     *
     * @param dslSourceText TurboDSL source program to validate and activate
     * @return immutable {@link ReloadResult}
     * @throws NullPointerException if {@code dslSourceText} is null
     */
    @Override
    public ReloadResult reloadRules(String dslSourceText) {
        Objects.requireNonNull(dslSourceText, "dslSourceText must not be null");
        List<SyntaxDiagnostic> diagnostics = new ArrayList<>();
        int parsedRuleCount = validateDslStructure(dslSourceText, diagnostics);

        rwLock.writeLock().lock();
        try {
            if (!diagnostics.isEmpty()) {
                return new ReloadResult(false, loadedRuleCount, diagnostics);
            }
            this.currentRulesSource = dslSourceText;
            this.loadedRuleCount = parsedRuleCount;
            return new ReloadResult(true, loadedRuleCount, List.of());
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String getCurrentRulesSource() {
        rwLock.readLock().lock();
        try {
            return currentRulesSource;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int getLoadedRuleCount() {
        rwLock.readLock().lock();
        try {
            return loadedRuleCount;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private static String findBlockingVeto(ActionSpec action, Set<String> activeVetoes) {
        if ("PROPOSE_PIT".equals(action.actionType) && activeVetoes.contains("PIT_CALL")) {
            return "PIT_CALL";
        }
        if ("SET_MODE".equals(action.actionType) && !action.arguments.isEmpty()) {
            String requestedMode = action.arguments.get(0);
            if (activeVetoes.contains(requestedMode)) {
                return requestedMode;
            }
        }
        return null;
    }

    private static int validateDslStructure(String sourceText, List<SyntaxDiagnostic> diagnostics) {
        if (sourceText.isBlank()) {
            diagnostics.add(new SyntaxDiagnostic(1, 0, "TurboDSL source must contain at least one RULE definition"));
            return 0;
        }

        String[] lines = sourceText.split("\\R", -1);
        int ruleCount = 0;
        int state = 0; // 0 = expecting RULE, 1 = expecting WHEN, 2 = expecting THEN
        int activeRuleLine = 1;

        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }

            if (state == 0) {
                Matcher matcher = RULE_HEADER_PATTERN.matcher(trimmed);
                if (!matcher.matches()) {
                    diagnostics.add(new SyntaxDiagnostic(
                            lineNo, 0, "Expected 'RULE \"<name>\" TYPE SAFETY|STRATEGY PRIORITY <int>:'"));
                    return 0;
                }
                activeRuleLine = lineNo;
                state = 1;
            } else if (state == 1) {
                if (!trimmed.startsWith("WHEN ") || trimmed.length() <= 5) {
                    diagnostics.add(new SyntaxDiagnostic(
                            lineNo, 0, "Expected 'WHEN <condition>' after RULE declaration on line " + activeRuleLine));
                    return 0;
                }
                state = 2;
            } else {
                if (!trimmed.startsWith("THEN ") || trimmed.length() <= 5) {
                    diagnostics.add(new SyntaxDiagnostic(
                            lineNo, 0, "Expected 'THEN <actions>' for RULE declared on line " + activeRuleLine));
                    return 0;
                }
                ruleCount++;
                state = 0;
            }
        }

        if (state != 0) {
            diagnostics.add(new SyntaxDiagnostic(
                    activeRuleLine, 0, "Incomplete RULE block starting on line " + activeRuleLine));
            return 0;
        }
        if (ruleCount == 0) {
            diagnostics.add(new SyntaxDiagnostic(1, 0, "No RULE blocks found in TurboDSL source"));
        }
        return ruleCount;
    }

    private static String loadDefaultRulesSource() {
        if (Files.isRegularFile(DEFAULT_RULES_PATH)) {
            try {
                return Files.readString(DEFAULT_RULES_PATH, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // Fall back to minimal header representation if file cannot be read
            }
        }
        return "# TurboLogic 2026 FIA Ruleset (15 built-in rules active)\n";
    }

    private static List<RuleSpec> buildCanonicalRules() {
        List<RuleSpec> specs = new ArrayList<>();

        // --- 6 SAFETY RULES ---
        specs.add(new RuleSpec(
                "PitLaneClosedVeto", "SAFETY", 100,
                t -> !boolVal(t, "track.pit_open"),
                List.of(
                        ActionSpec.of("VETO", "PIT_CALL"),
                        ActionSpec.of("RADIO", "Pit lane closed by Race Control, stay out")
                )
        ));

        specs.add(new RuleSpec(
                "FuelSampleReserveInvariant", "SAFETY", 98,
                t -> dblVal(t, "fuel.kg") < (intVal(t, "race.laps_left") * dblVal(t, "fuel.burn_per_lap")) + 1.2,
                List.of(
                        ActionSpec.of("ENFORCE", "LIFT_AND_COAST"),
                        ActionSpec.of("VETO", "PUSH_MODE"),
                        ActionSpec.of("RADIO", "Fuel critical for 1L FIA sample, lift and coast 100m")
                )
        ));

        specs.add(new RuleSpec(
                "CriticalPunctureFusionAbort", "SAFETY", 97,
                t -> (strVal(t, "radio.tag").equals("VIBRATION_SEVERE") || strVal(t, "radio.tag").equals("PUNCTURE"))
                        && dblVal(t, "tire.pressure_psi") <= 17.5
                        && boolVal(t, "track.pit_open"),
                List.of(
                        ActionSpec.of("ENFORCE", "EMERGENCY_PIT"),
                        ActionSpec.of("PROPOSE_PIT", "PUNCTURE_ABORT", "FRESH_SET"),
                        ActionSpec.of("RADIO", "Telemetry confirms pressure drop, box immediately slow speed")
                )
        ));

        specs.add(new RuleSpec(
                "MandatoryStintCapInvariant", "SAFETY", 96,
                t -> intVal(t, "tire.stint_cap") > 0
                        && intVal(t, "tire.laps_on_set") >= intVal(t, "tire.stint_cap") - 1
                        && boolVal(t, "track.pit_open"),
                List.of(
                        ActionSpec.of("ENFORCE", "MANDATORY_PIT"),
                        ActionSpec.of("PROPOSE_PIT", "STINT_CAP_LIMIT", "NEXT_AVAILABLE"),
                        ActionSpec.of("RADIO", "Pirelli mandatory stint cap reached, box this lap")
                )
        ));

        specs.add(new RuleSpec(
                "MandatoryTwoCompoundCompliance", "SAFETY", 95,
                t -> !boolVal(t, "race.is_wet_race")
                        && intVal(t, "tire.dry_compounds_used") < 2
                        && intVal(t, "race.laps_left") <= 4
                        && boolVal(t, "track.pit_open"),
                List.of(
                        ActionSpec.of("ENFORCE", "MANDATORY_PIT"),
                        ActionSpec.of("PROPOSE_PIT", "TWO_COMPOUND_RULE", "ALTERNATE_DRY"),
                        ActionSpec.of("RADIO", "Box this lap for second dry compound to satisfy FIA rule")
                )
        ));

        specs.add(new RuleSpec(
                "WetWeatherBoostAndAeroLockout", "SAFETY", 94,
                t -> dblVal(t, "track.wetness") >= 30.0 || boolVal(t, "track.low_grip"),
                List.of(
                        ActionSpec.of("VETO", "BOOST_MODE"),
                        ActionSpec.of("ENFORCE", "LOW_GRIP_AERO_ONLY"),
                        ActionSpec.of("RADIO", "Low grip conditions, Boost banned and Active Aero restricted")
                )
        ));

        // --- 9 STRATEGY RULES ---
        specs.add(new RuleSpec(
                "RedFlagFreeCompoundChange", "STRATEGY", 92,
                t -> strVal(t, "track.flag").equals("RED") && intVal(t, "tire.laps_on_set") >= 8,
                List.of(
                        ActionSpec.of("PROPOSE_PIT", "RED_FLAG_SWAP", "FRESH_OPTIMAL"),
                        ActionSpec.of("RADIO", "Red flag suspension, prepare free tyre swap in pit lane")
                )
        ));

        specs.add(new RuleSpec(
                "WetCrossoverToIntermediates", "STRATEGY", 89,
                t -> boolVal(t, "track.pit_open")
                        && Set.of("SOFT", "MEDIUM", "HARD").contains(strVal(t, "tire.compound"))
                        && (dblVal(t, "track.wetness") >= 35.0
                        || (strVal(t, "radio.tag").equals("RAIN_HEAVY")
                        && dblVal(t, "telemetry.sector_loss_sec") >= 1.8)),
                List.of(
                        ActionSpec.of("PROPOSE_PIT", "WET_CROSSOVER", "INTERMEDIATE"),
                        ActionSpec.of("RADIO", "Wet crossover reached, box this lap for Intermediates")
                )
        ));

        specs.add(new RuleSpec(
                "SafetyCarCheapStopWindow", "STRATEGY", 88,
                t -> (strVal(t, "track.flag").equals("SC") || strVal(t, "track.flag").equals("VSC"))
                        && boolVal(t, "track.pit_open")
                        && dblVal(t, "tire.wear") >= 45.0
                        && intVal(t, "race.laps_left") >= 6,
                List.of(
                        ActionSpec.of("PROPOSE_PIT", "SC_CHEAP_STOP", "HARD"),
                        ActionSpec.of("RADIO", "Safety Car cheap pit window open, box this lap for Hards")
                )
        ));

        specs.add(new RuleSpec(
                "DryCrossoverToSlicks", "STRATEGY", 85,
                t -> boolVal(t, "track.pit_open")
                        && Set.of("INTERMEDIATE", "WET").contains(strVal(t, "tire.compound"))
                        && dblVal(t, "track.wetness") <= 18.0
                        && boolVal(t, "telemetry.dry_line_formed")
                        && dblVal(t, "tire.carcass_temp") >= 102.0,
                List.of(
                        ActionSpec.of("PROPOSE_PIT", "DRY_CROSSOVER", "MEDIUM"),
                        ActionSpec.of("RADIO", "Dry line formed and inters overheating, box for Mediums")
                )
        ));

        specs.add(new RuleSpec(
                "CleanAirUndercutAttack", "STRATEGY", 82,
                t -> strVal(t, "track.flag").equals("GREEN")
                        && boolVal(t, "track.pit_open")
                        && dblVal(t, "race.gap_ahead") <= 2.3
                        && dblVal(t, "tire.wear") >= 65.0
                        && !boolVal(t, "race.rejoin_traffic")
                        && !strVal(t, "tire.compound").equals("HARD"),
                List.of(
                        ActionSpec.of("PROPOSE_PIT", "UNDERCUT", "HARD"),
                        ActionSpec.of("RADIO", "Car ahead in range with clean air exit, box to undercut")
                )
        ));

        specs.add(new RuleSpec(
                "RivalTrafficOvercutExtension", "STRATEGY", 80,
                t -> strVal(t, "track.flag").equals("GREEN")
                        && boolVal(t, "race.rival_just_pitted")
                        && boolVal(t, "race.rival_in_traffic")
                        && dblVal(t, "tire.wear") < 72.0
                        && dblVal(t, "telemetry.lap_delta") <= 0.35,
                List.of(
                        ActionSpec.of("HOLD_POSITION", "OVERCUT_PUSH"),
                        ActionSpec.of("SET_MODE", "PUSH_MODE"),
                        ActionSpec.of("RADIO", "Rival rejoined in traffic, stay out and push for overcut")
                )
        ));

        specs.add(new RuleSpec(
                "OvertakeModeDeployment", "STRATEGY", 78,
                t -> dblVal(t, "race.gap_ahead") <= 1.0
                        && strVal(t, "track.flag").equals("GREEN")
                        && !boolVal(t, "track.low_grip")
                        && dblVal(t, "ers.battery_pct") >= 45.0
                        && !boolVal(t, "fuel.saving_active"),
                List.of(
                        ActionSpec.of("SET_MODE", "OVERTAKE_MODE"),
                        ActionSpec.of("RADIO", "Inside one second at detection, Overtake Mode authorized on straight")
                )
        ));

        specs.add(new RuleSpec(
                "RadioGrainingTelemetryCrossCheck", "STRATEGY", 76,
                t -> strVal(t, "radio.tag").equals("GRAINING")
                        && dblVal(t, "tire.carcass_temp") < 105.0
                        && dblVal(t, "telemetry.lap_delta") <= 0.45
                        && dblVal(t, "tire.wear") < 70.0,
                List.of(
                        ActionSpec.of("HOLD_POSITION", "MANAGE_GRAINING"),
                        ActionSpec.of("RADIO", "Telemetry shows healthy pace and temps, stay out and manage graining")
                )
        ));

        specs.add(new RuleSpec(
                "ERSBatteryHarvestMode", "STRATEGY", 74,
                t -> dblVal(t, "ers.battery_pct") <= 22.0
                        && dblVal(t, "race.gap_behind") >= 2.2
                        && strVal(t, "track.flag").equals("GREEN"),
                List.of(
                        ActionSpec.of("SET_MODE", "RECHARGE_SUPER_CLIP"),
                        ActionSpec.of("RADIO", "Battery low with safe gap behind, engage super-clipping recharge")
                )
        ));

        return specs;
    }

    private static double dblVal(Map<String, Object> t, String key) {
        return TelemetrySchema.requireFiniteDouble(t, key);
    }

    private static int intVal(Map<String, Object> t, String key) {
        return TelemetrySchema.requireInt(t, key);
    }

    private static boolean boolVal(Map<String, Object> t, String key) {
        return TelemetrySchema.requireBoolean(t, key);
    }

    private static String strVal(Map<String, Object> t, String key) {
        return TelemetrySchema.requireString(t, key).trim().toUpperCase(Locale.ROOT);
    }

    private record ActionSpec(String actionType, List<String> arguments) {
        private static ActionSpec of(String actionType, String... args) {
            return new ActionSpec(actionType, List.of(args));
        }
    }

    private record RuleSpec(
            String name,
            String type,
            int priority,
            Predicate<Map<String, Object>> condition,
            List<ActionSpec> actions
    ) {
    }
}
