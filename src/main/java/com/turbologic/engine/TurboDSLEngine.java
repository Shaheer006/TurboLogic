package com.turbologic.engine;

import com.turbologic.dsl.ActionType;
import com.turbologic.dsl.CompilationResult;
import com.turbologic.dsl.Expr;
import com.turbologic.dsl.Program;
import com.turbologic.dsl.Rule;
import com.turbologic.dsl.TurboDSLCompiler;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioMessageRecord;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.RuleEngine;
import com.turbologic.shared.SyntaxDiagnostic;
import com.turbologic.shared.TurboEvaluationException;
import com.turbologic.shared.TurboSyntaxException;
import com.turbologic.shared.VetoedActionRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic rule engine that runs SAFETY rules first and lets them veto STRATEGY actions.
 *
 * <p><b>Thread safety:</b> the only mutable state is one atomic reference to an immutable
 * {@link Program}. Each evaluation reads it once, so a reload on another thread affects later
 * evaluations but never one already in progress.
 */
public final class TurboDSLEngine implements RuleEngine {

    private static final String PIT_CALL = "PIT_CALL";
    private static final String BOOST_MODE = "BOOST_MODE";

    /** Every mode that deploys extra electrical power; a BOOST_MODE veto blocks all of them. */
    private static final Set<String> BOOST_MODES =
            Set.of(BOOST_MODE, "BOOST", "OVERTAKE_MODE", "OVERTAKE");

    private final AtomicReference<Program> active;

    /**
     * Creates an engine with an initial ruleset.
     *
     * <p><b>Preconditions:</b> {@code dslSourceText} is valid TurboDSL.
     * <p><b>Postconditions:</b> {@link #getCurrentRulesSource()} equals {@code dslSourceText}.
     *
     * @param dslSourceText complete TurboDSL text
     * @throws IllegalArgumentException if {@code dslSourceText} is null
     * @throws TurboSyntaxException     if it is invalid; describes the first error found
     */
    public TurboDSLEngine(String dslSourceText) {
        CompilationResult result = TurboDSLCompiler.compile(dslSourceText);
        this.active = new AtomicReference<>(result.program().orElseThrow(() -> {
            SyntaxDiagnostic first = result.errors().get(0);
            return new TurboSyntaxException(first.line(), first.column(), first.message());
        }));
    }

    /**
     * Creates an engine from a ruleset file such as {@code rules/f1_strategy.turbo}.
     *
     * <p><b>Preconditions:</b> {@code rulesFile} is a readable UTF-8 file of valid TurboDSL.
     * <p><b>Postconditions:</b> the engine is loaded with that file's rules.
     *
     * @param rulesFile path of the ruleset
     * @return a new engine
     * @throws IOException          if the file cannot be read
     * @throws TurboSyntaxException if the rules are invalid; describes the first error found
     */
    public static TurboDSLEngine fromFile(Path rulesFile) throws IOException {
        return new TurboDSLEngine(Files.readString(rulesFile));
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>Preconditions:</b> {@code telemetrySnapshot} holds all 26 canonical fields with
     * legal values. Nested maps are accepted as well as flat dotted ones.
     * <p><b>Postconditions:</b> actions are listed in execution order: SAFETY before STRATEGY,
     * each by descending priority. SAFETY actions are never vetoed. If any action of a STRATEGY
     * rule is vetoed, that rule's radio calls are dropped but its other actions still run.
     * A mode veto blocks the mode of the same name, and {@code BOOST_MODE} also blocks
     * {@code BOOST}, {@code OVERTAKE_MODE}, and {@code OVERTAKE}.
     */
    @Override
    public EvaluationReport evaluate(Map<String, Object> telemetrySnapshot)
            throws TurboEvaluationException {
        Program program = active.get();
        ExpressionEvaluator evaluator =
                new ExpressionEvaluator(RaceStateContext.fromMap(telemetrySnapshot));

        // Step 1: find every matching rule before any of them acts.
        List<FiredRule> safety = match(program.rulesByPriority(Rule.Type.SAFETY), evaluator);
        List<FiredRule> strategy = match(program.rulesByPriority(Rule.Type.STRATEGY), evaluator);

        Set<String> vetoes = new LinkedHashSet<>();
        List<ActionRecord> executed = new ArrayList<>();
        List<VetoedActionRecord> vetoed = new ArrayList<>();
        List<RadioMessageRecord> radio = new ArrayList<>();

        // Step 2: run every SAFETY rule and collect its vetoes.
        for (FiredRule rule : safety) {
            for (ActionRecord action : rule.actions()) {
                if (isType(action, ActionType.VETO)) {
                    vetoes.add(action.arguments().get(0));
                }
                execute(action, executed, radio);
            }
        }

        // Step 3: run the STRATEGY rules against the complete veto set.
        for (FiredRule rule : strategy) {
            boolean conflicting = rule.actions().stream().anyMatch(a -> blockingVeto(a, vetoes) != null);
            for (ActionRecord action : rule.actions()) {
                String veto = blockingVeto(action, vetoes);
                if (veto != null) {
                    vetoed.add(new VetoedActionRecord(action.ruleName(), action.actionType(),
                            action.arguments(), veto));
                } else if (!(conflicting && isType(action, ActionType.RADIO))) {
                    execute(action, executed, radio);
                }
            }
        }
        return new EvaluationReport(names(safety), names(strategy), List.copyOf(vetoes),
                executed, vetoed, radio);
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>Preconditions:</b> {@code dslSourceText} is non-null.
     * <p><b>Postconditions:</b> on failure the previous rules stay active, and the result lists
     * every error found.
     *
     * @throws IllegalArgumentException if {@code dslSourceText} is null
     */
    @Override
    public ReloadResult reloadRules(String dslSourceText) {
        CompilationResult result = TurboDSLCompiler.compile(dslSourceText);
        if (result.program().isEmpty()) {
            return new ReloadResult(false, getLoadedRuleCount(), result.errors());
        }
        Program program = result.program().get();
        active.set(program);
        return new ReloadResult(true, program.rules().size(), List.of());
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is the text of the last successful load.
     */
    @Override
    public String getCurrentRulesSource() {
        return active.get().source();
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is the rule count of the last successful load.
     */
    @Override
    public int getLoadedRuleCount() {
        return active.get().rules().size();
    }

    /** A rule whose condition held, with its action arguments already computed. */
    private record FiredRule(String name, List<ActionRecord> actions) {
    }

    private static List<FiredRule> match(List<Rule> rules, ExpressionEvaluator evaluator) {
        List<FiredRule> fired = new ArrayList<>();
        for (Rule rule : rules) {
            try {
                if (evaluator.isTrue(rule.condition())) {
                    fired.add(new FiredRule(rule.name(), resolveActions(rule, evaluator)));
                }
            } catch (TurboEvaluationException e) {
                throw new TurboEvaluationException("Rule " + rule.name() + ": " + e.getMessage(), e);
            }
        }
        return fired;
    }

    private static List<ActionRecord> resolveActions(Rule rule, ExpressionEvaluator evaluator) {
        List<ActionRecord> actions = new ArrayList<>();
        for (Rule.Action action : rule.actions()) {
            List<String> arguments = new ArrayList<>();
            for (Expr argument : action.arguments()) {
                arguments.add(String.valueOf(evaluator.evaluate(argument)));
            }
            actions.add(new ActionRecord(rule.name(), rule.type().name(), rule.priority(),
                    action.type().name(), arguments));
        }
        return actions;
    }

    private static void execute(ActionRecord action, List<ActionRecord> executed,
                                List<RadioMessageRecord> radio) {
        executed.add(action);
        if (isType(action, ActionType.RADIO)) {
            radio.add(new RadioMessageRecord(action.ruleType(), action.priority(),
                    action.ruleName(), action.arguments().get(0)));
        }
    }

    /** Returns the active veto that blocks this action, or null if the action may run. */
    private static String blockingVeto(ActionRecord action, Set<String> vetoes) {
        if (isType(action, ActionType.PROPOSE_PIT)) {
            return vetoes.contains(PIT_CALL) ? PIT_CALL : null;
        }
        if (isType(action, ActionType.SET_MODE)) {
            String mode = action.arguments().get(0);
            if (vetoes.contains(mode)) {
                return mode;
            }
            if (BOOST_MODES.contains(mode) && vetoes.contains(BOOST_MODE)) {
                return BOOST_MODE;
            }
        }
        return null;
    }

    private static boolean isType(ActionRecord action, ActionType type) {
        return action.actionType().equals(type.name());
    }

    private static List<String> names(List<FiredRule> rules) {
        return rules.stream().map(FiredRule::name).toList();
    }
}
