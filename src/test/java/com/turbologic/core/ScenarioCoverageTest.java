package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioMessageRecord;
import com.turbologic.shared.VetoedActionRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/*
 * Runs the canonical rules against every scenario in scenarios/race_telemetry.json.
 *
 * Equivalence Partitions:
 *   - neutral baseline (no rule fires)
 *   - one SAFETY rule, one STRATEGY rule, or both in the same lap
 *   - SAFETY and STRATEGY in conflict (S03 mode veto, S04 pit veto) and not in conflict (S09)
 * Boundary Values:
 *   - covered per rule in RuleBoundaryTest
 * Rep-Exposure Attacks:
 *   - covered in RepExposureTest
 */
class ScenarioCoverageTest {

    private static TurboDSLEngine engine;

    @BeforeAll
    static void loadCanonicalRules() throws IOException {
        engine = TurboDSLEngine.fromFile(Path.of("rules", "f1_strategy.turbo"));
    }

    private static EvaluationReport run(String scenarioId) {
        RaceStateContext state = RaceStateContext.fromMap(TelemetryFixtures.baseline())
                .withOverrides(TelemetryFixtures.overridesOf(scenarioId));
        return engine.evaluate(state.asMap());
    }

    @Test
    void baselineIsSilent() {
        assertEquals(EvaluationReport.empty(), engine.evaluate(TelemetryFixtures.baseline()));
    }

    // "-" means none. The radio column lists the rules whose radio call was sent.
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "S01_CleanAirUndercut             | -                              | CleanAirUndercutAttack           | -          | -           | CleanAirUndercutAttack",
            "S02_CleanOvercutExtension        | -                              | RivalTrafficOvercutExtension     | -          | -           | RivalTrafficOvercutExtension",
            "S03_FuelVetoBlocksOvercutPush    | FuelSampleReserveInvariant     | RivalTrafficOvercutExtension     | PUSH_MODE  | SET_MODE    | FuelSampleReserveInvariant",
            "S04_PitClosedVetoesRedFlagSwap   | PitLaneClosedVeto              | RedFlagFreeCompoundChange        | PIT_CALL   | PROPOSE_PIT | PitLaneClosedVeto",
            "S05_RedFlagFreeSwapAllowed       | -                              | RedFlagFreeCompoundChange        | -          | -           | RedFlagFreeCompoundChange",
            "S06_PunctureRadioTelemetryFusion | CriticalPunctureFusionAbort    | -                                | -          | -           | CriticalPunctureFusionAbort",
            "S07_QatarMandatoryStintCap       | MandatoryStintCapInvariant     | -                                | -          | -           | MandatoryStintCapInvariant",
            "S08_MandatoryTwoCompoundRule     | MandatoryTwoCompoundCompliance | -                                | -          | -           | MandatoryTwoCompoundCompliance",
            "S09_WetCrossoverAndBoostLockout  | WetWeatherBoostAndAeroLockout  | WetCrossoverToIntermediates      | BOOST_MODE | -           | WetWeatherBoostAndAeroLockout WetCrossoverToIntermediates",
            "S10_SafetyCarCheapStop           | -                              | SafetyCarCheapStopWindow         | -          | -           | SafetyCarCheapStopWindow",
            "S11_DryLineCrossoverToSlicks     | -                              | DryCrossoverToSlicks             | -          | -           | DryCrossoverToSlicks",
            "S12_OvertakeModeAttack           | -                              | OvertakeModeDeployment           | -          | -           | OvertakeModeDeployment",
            "S13_RadioGrainingCrossCheck      | -                              | RadioGrainingTelemetryCrossCheck | -          | -           | RadioGrainingTelemetryCrossCheck",
            "S14_ERSBatterySuperClip          | -                              | ERSBatteryHarvestMode            | -          | -           | ERSBatteryHarvestMode"
    })
    void scenarioGivesTheExpectedReport(String id, String safety, String strategy, String vetoes,
                                        String blocked, String radio) {
        EvaluationReport report = run(id);

        assertEquals(words(safety), report.triggeredSafetyRules());
        assertEquals(words(strategy), report.triggeredStrategyRules());
        assertEquals(words(vetoes), report.activeVetoes());
        assertEquals(words(blocked), report.vetoedActions().stream().map(VetoedActionRecord::actionType).toList());
        assertEquals(words(radio), report.radioMessages().stream().map(RadioMessageRecord::ruleName).toList());
    }

    @Test
    void theScenariosFireAllFifteenRules() {
        Set<String> fired = new HashSet<>();
        for (Map<String, Object> scenario : TelemetryFixtures.scenarios()) {
            EvaluationReport report = run((String) scenario.get("id"));
            fired.addAll(report.triggeredSafetyRules());
            fired.addAll(report.triggeredStrategyRules());
        }
        assertEquals(15, fired.size());
    }

    private static List<String> words(String cell) {
        return cell.equals("-") ? List.of() : List.of(cell.split(" "));
    }
}
