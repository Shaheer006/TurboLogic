package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.TurboEvaluationException;
import com.turbologic.shared.TurboSyntaxException;
import com.turbologic.shared.VetoedActionRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - matched rules: none, strategy only, safety and strategy in conflict
 *   - vetoed strategy rule: every action blocked, or only some of them
 *   - mode under a BOOST_MODE veto: boost-type (blocked) or any other (allowed)
 *   - runtime errors: missing field, division by zero, incompatible types
 *   - reload: valid, syntax error, semantic error
 * Boundary Values:
 *   - fuel exactly at the reserve limit and just below it
 *   - a zero divisor guarded by AND
 * Rep-Exposure Attacks:
 *   - the caller's telemetry map is unchanged by evaluate
 */
class TurboDSLEngineTest {

    private static final RaceStateContext BASELINE =
            RaceStateContext.fromMap(TelemetryFixtures.baseline());

    private TurboDSLEngine engine;

    @BeforeEach
    void loadCanonicalRules() throws IOException {
        engine = TurboDSLEngine.fromFile(Path.of("rules", "f1_strategy.turbo"));
    }

    private EvaluationReport evaluate(Map<String, Object> overrides) {
        return engine.evaluate(BASELINE.withOverrides(overrides).asMap());
    }

    private static String rule(String condition) {
        return "RULE \"Custom\" TYPE STRATEGY PRIORITY 1: WHEN " + condition + " THEN RADIO(\"fired\")";
    }

    private static List<String> actionTypes(EvaluationReport report) {
        return report.executedActions().stream().map(ActionRecord::actionType).toList();
    }

    @Test
    void neutralBaselineIsSilentForFlatAndNestedInput() {
        assertEquals(EvaluationReport.empty(), engine.evaluate(BASELINE.asMap()));
        assertEquals(EvaluationReport.empty(), engine.evaluate(TelemetryFixtures.baseline()));
    }

    @Test
    void modeVetoBlocksTheModeAndItsRadioButNotHoldPosition() {
        EvaluationReport report = evaluate(Map.of("fuel.kg", 28.0, "race.rival_just_pitted", true,
                "race.rival_in_traffic", true, "tire.wear", 58, "telemetry.lap_delta", 0.22));

        assertEquals(List.of("FuelSampleReserveInvariant"), report.triggeredSafetyRules());
        assertEquals(List.of("RivalTrafficOvercutExtension"), report.triggeredStrategyRules());
        assertEquals(List.of("PUSH_MODE"), report.activeVetoes());
        assertEquals(List.of(new VetoedActionRecord("RivalTrafficOvercutExtension", "SET_MODE",
                List.of("PUSH_MODE"), "PUSH_MODE")), report.vetoedActions());
        assertEquals(List.of("ENFORCE", "VETO", "RADIO", "HOLD_POSITION"), actionTypes(report));
        assertEquals(1, report.radioMessages().size());
        assertEquals("FuelSampleReserveInvariant", report.radioMessages().get(0).ruleName());
    }

    @Test
    void closedPitLaneBlocksPitProposals() {
        EvaluationReport report = evaluate(
                Map.of("track.pit_open", false, "track.flag", "RED", "tire.laps_on_set", 12));

        assertEquals(List.of("PIT_CALL"), report.activeVetoes());
        assertEquals(List.of(new VetoedActionRecord("RedFlagFreeCompoundChange", "PROPOSE_PIT",
                List.of("RED_FLAG_SWAP", "FRESH_OPTIMAL"), "PIT_CALL")), report.vetoedActions());
        assertEquals(List.of("VETO", "RADIO"), actionTypes(report));
        assertEquals("PitLaneClosedVeto", report.radioMessages().get(0).ruleName());
    }

    @Test
    void boostVetoOnAWetTrackBlocksOvertakeModeAndItsRadio() {
        // Wetness alone triggers the veto here; low_grip is still false, so the overtake rule matches.
        EvaluationReport report = evaluate(Map.of("track.wetness", 30, "race.gap_ahead", 0.7));

        assertEquals(List.of("OvertakeModeDeployment"), report.triggeredStrategyRules());
        assertEquals(List.of("BOOST_MODE"), report.activeVetoes());
        assertEquals(List.of(new VetoedActionRecord("OvertakeModeDeployment", "SET_MODE",
                List.of("OVERTAKE_MODE"), "BOOST_MODE")), report.vetoedActions());
        assertEquals(1, report.radioMessages().size());
        assertEquals("WetWeatherBoostAndAeroLockout", report.radioMessages().get(0).ruleName());
    }

    @ParameterizedTest
    @CsvSource({"BOOST_MODE, true", "BOOST, true", "OVERTAKE_MODE, true", "OVERTAKE, true",
            "PUSH_MODE, false", "RECHARGE_SUPER_CLIP, false"})
    void boostVetoBlocksExactlyTheBoostModes(String mode, boolean blocked) {
        engine.reloadRules("RULE \"Veto\" TYPE SAFETY PRIORITY 2: WHEN true THEN VETO(\"BOOST_MODE\")\n"
                + "RULE \"Mode\" TYPE STRATEGY PRIORITY 1: WHEN true THEN SET_MODE(\"" + mode
                + "\") AND RADIO(\"go\")");

        EvaluationReport report = engine.evaluate(BASELINE.asMap());

        assertEquals(blocked ? 1 : 0, report.vetoedActions().size());
        assertEquals(blocked ? 0 : 1, report.radioMessages().size());
    }

    @Test
    void safetyRulesRunByDescendingPriority() {
        EvaluationReport report = evaluate(Map.of("track.pit_open", false, "fuel.kg", 1.0, "track.low_grip", true));

        assertEquals(List.of("PitLaneClosedVeto", "FuelSampleReserveInvariant",
                "WetWeatherBoostAndAeroLockout"), report.triggeredSafetyRules());
        assertEquals(List.of("PIT_CALL", "PUSH_MODE", "BOOST_MODE"), report.activeVetoes());
    }

    @Test
    void fuelReserveLimitIsExclusive() {
        // With no laps left the limit is exactly 1.2 kg.
        assertTrue(evaluate(Map.of("race.laps_left", 0, "fuel.kg", 1.2)).triggeredSafetyRules().isEmpty());
        assertEquals(List.of("FuelSampleReserveInvariant"),
                evaluate(Map.of("race.laps_left", 0, "fuel.kg", 1.199)).triggeredSafetyRules());
    }

    @Test
    void missingFieldStopsTheEvaluation() {
        Map<String, Object> snapshot = new HashMap<>(BASELINE.asMap());
        snapshot.remove("ers.battery_pct");

        assertThrows(TurboEvaluationException.class, () -> engine.evaluate(snapshot));
        assertThrows(IllegalArgumentException.class, () -> engine.evaluate(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "fuel.kg / tire.stint_cap > 1", // stint_cap is 0 in the baseline
            "tire.wear == \"HIGH\"",
            "track.flag > 3",
            "track.flag IN \"GREEN\"",
            "NOT tire.wear",
            "tire.wear"
    })
    void runtimeErrorsNameTheRule(String condition) {
        assertTrue(engine.reloadRules(rule(condition)).success());

        TurboEvaluationException error = assertThrows(TurboEvaluationException.class,
                () -> engine.evaluate(BASELINE.asMap()));
        assertTrue(error.getMessage().startsWith("Rule Custom: "));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "NOT (tire.stint_cap != 0 AND fuel.kg / tire.stint_cap > 1)", // guarded division
            "race.laps_left == 20.0",
            "fuel.kg - 2 * 10 - 2 == 20",
            "-fuel.kg < 0",
            "tire.compound IN [\"SOFT\", \"MEDIUM\"]",
            "NOT tire.compound IN []"
    })
    void expressionsEvaluateAsWritten(String condition) {
        engine.reloadRules(rule(condition));

        assertEquals(List.of("Custom"), engine.evaluate(BASELINE.asMap()).triggeredStrategyRules());
    }

    @Test
    void successfulReloadReplacesTheRules() {
        String source = rule("true");

        assertEquals(new ReloadResult(true, 1, List.of()), engine.reloadRules(source));
        assertEquals(1, engine.getLoadedRuleCount());
        assertEquals(source, engine.getCurrentRulesSource());
    }

    @ParameterizedTest
    @ValueSource(strings = {"RULE broken", "RULE \"A\" TYPE SAFETY PRIORITY 1: WHEN tyre.wear > 1 THEN VETO(\"X\")"})
    void failedReloadKeepsThePreviousRules(String invalid) {
        String before = engine.getCurrentRulesSource();

        ReloadResult result = engine.reloadRules(invalid);

        assertFalse(result.success());
        assertEquals(15, result.loadedRuleCount());
        assertFalse(result.errors().isEmpty());
        assertEquals(before, engine.getCurrentRulesSource());
        assertEquals(List.of("PitLaneClosedVeto"),
                evaluate(Map.of("track.pit_open", false)).triggeredSafetyRules());
    }

    @Test
    void invalidInitialRulesAreRejectedWithTheirPosition() {
        TurboSyntaxException error = assertThrows(TurboSyntaxException.class,
                () -> new TurboDSLEngine(rule("tyre.wear > 1")));

        assertEquals(1, error.getLine());
        assertEquals("Unknown telemetry field: tyre.wear", error.getMessage());
    }

    @Test
    void evaluateDoesNotChangeTheCallersMap() {
        Map<String, Object> snapshot = new HashMap<>(BASELINE.asMap());

        engine.evaluate(snapshot);

        assertEquals(BASELINE.asMap(), snapshot);
    }
}
