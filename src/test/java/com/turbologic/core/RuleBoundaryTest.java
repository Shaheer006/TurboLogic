package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.EvaluationReport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - for each rule: every condition true (fires), or exactly one condition false (silent)
 * Boundary Values:
 *   - each numeric threshold, paired with the nearest value on the other side
 * Rep-Exposure Attacks:
 *   - covered in RepExposureTest
 */
class RuleBoundaryTest {

    private static TurboDSLEngine engine;

    @BeforeAll
    static void loadCanonicalRules() throws IOException {
        engine = TurboDSLEngine.fromFile(Path.of("rules", "f1_strategy.turbo"));
    }

    private static RaceStateContext setup(String scenarioId) {
        RaceStateContext baseline = RaceStateContext.fromMap(TelemetryFixtures.baseline());
        return scenarioId.equals("BASELINE")
                ? baseline
                : baseline.withOverrides(TelemetryFixtures.overridesOf(scenarioId));
    }

    private static boolean fires(String rule, RaceStateContext state) {
        EvaluationReport report = engine.evaluate(state.asMap());
        return report.triggeredSafetyRules().contains(rule) || report.triggeredStrategyRules().contains(rule);
    }

    // Starts from the setup scenario and changes one field, first to a firing value, then to a silent one.
    @ParameterizedTest(name = "{0}: {2} = {3} fires, {4} does not")
    @CsvSource(delimiter = '|', value = {
            "PitLaneClosedVeto                | BASELINE                         | track.pit_open           | false            | true",
            "FuelSampleReserveInvariant       | BASELINE                         | fuel.kg                  | 33.199           | 33.2",
            "CriticalPunctureFusionAbort      | S06_PunctureRadioTelemetryFusion | tire.pressure_psi        | 17.5             | 17.501",
            "CriticalPunctureFusionAbort      | S06_PunctureRadioTelemetryFusion | radio.tag                | VIBRATION_SEVERE | NONE",
            "CriticalPunctureFusionAbort      | S06_PunctureRadioTelemetryFusion | track.pit_open           | true             | false",
            "MandatoryStintCapInvariant       | S07_QatarMandatoryStintCap       | tire.laps_on_set         | 26               | 25",
            "MandatoryStintCapInvariant       | S07_QatarMandatoryStintCap       | tire.stint_cap           | 27               | 28",
            "MandatoryStintCapInvariant       | S07_QatarMandatoryStintCap       | tire.stint_cap           | 1                | 0",
            "MandatoryStintCapInvariant       | S07_QatarMandatoryStintCap       | track.pit_open           | true             | false",
            "MandatoryTwoCompoundCompliance   | S08_MandatoryTwoCompoundRule     | tire.dry_compounds_used  | 1                | 2",
            "MandatoryTwoCompoundCompliance   | S08_MandatoryTwoCompoundRule     | race.laps_left           | 4                | 5",
            "MandatoryTwoCompoundCompliance   | S08_MandatoryTwoCompoundRule     | race.is_wet_race         | false            | true",
            "MandatoryTwoCompoundCompliance   | S08_MandatoryTwoCompoundRule     | track.pit_open           | true             | false",
            "WetWeatherBoostAndAeroLockout    | BASELINE                         | track.wetness            | 30               | 29.999",
            "WetWeatherBoostAndAeroLockout    | BASELINE                         | track.low_grip           | true             | false",
            "RedFlagFreeCompoundChange        | S05_RedFlagFreeSwapAllowed       | tire.laps_on_set         | 8                | 7",
            "RedFlagFreeCompoundChange        | S05_RedFlagFreeSwapAllowed       | track.flag               | RED              | SC",
            "WetCrossoverToIntermediates      | BASELINE                         | track.wetness            | 35               | 34.999",
            "WetCrossoverToIntermediates      | S09_WetCrossoverAndBoostLockout  | tire.compound            | HARD             | INTERMEDIATE",
            "WetCrossoverToIntermediates      | S09_WetCrossoverAndBoostLockout  | track.pit_open           | true             | false",
            "SafetyCarCheapStopWindow         | S10_SafetyCarCheapStop           | track.flag               | VSC              | GREEN",
            "SafetyCarCheapStopWindow         | S10_SafetyCarCheapStop           | tire.wear                | 45               | 44.999",
            "SafetyCarCheapStopWindow         | S10_SafetyCarCheapStop           | race.laps_left           | 6                | 5",
            "SafetyCarCheapStopWindow         | S10_SafetyCarCheapStop           | track.pit_open           | true             | false",
            "DryCrossoverToSlicks             | S11_DryLineCrossoverToSlicks     | track.wetness            | 18               | 18.001",
            "DryCrossoverToSlicks             | S11_DryLineCrossoverToSlicks     | tire.carcass_temp        | 102              | 101.999",
            "DryCrossoverToSlicks             | S11_DryLineCrossoverToSlicks     | telemetry.dry_line_formed | true            | false",
            "DryCrossoverToSlicks             | S11_DryLineCrossoverToSlicks     | tire.compound            | WET              | MEDIUM",
            "DryCrossoverToSlicks             | S11_DryLineCrossoverToSlicks     | track.pit_open           | true             | false",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | race.gap_ahead           | 2.3              | 2.301",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | tire.wear                | 65               | 64.999",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | race.rejoin_traffic      | false            | true",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | tire.compound            | SOFT             | HARD",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | track.flag               | GREEN            | VSC",
            "CleanAirUndercutAttack           | S01_CleanAirUndercut             | track.pit_open           | true             | false",
            "RivalTrafficOvercutExtension     | S02_CleanOvercutExtension        | tire.wear                | 71.999           | 72",
            "RivalTrafficOvercutExtension     | S02_CleanOvercutExtension        | telemetry.lap_delta      | 0.35             | 0.351",
            "RivalTrafficOvercutExtension     | S02_CleanOvercutExtension        | race.rival_just_pitted   | true             | false",
            "RivalTrafficOvercutExtension     | S02_CleanOvercutExtension        | race.rival_in_traffic    | true             | false",
            "RivalTrafficOvercutExtension     | S02_CleanOvercutExtension        | track.flag               | GREEN            | SC",
            "OvertakeModeDeployment           | S12_OvertakeModeAttack           | race.gap_ahead           | 1.0              | 1.001",
            "OvertakeModeDeployment           | S12_OvertakeModeAttack           | ers.battery_pct          | 45               | 44.999",
            "OvertakeModeDeployment           | S12_OvertakeModeAttack           | fuel.saving_active       | false            | true",
            "OvertakeModeDeployment           | S12_OvertakeModeAttack           | track.low_grip           | false            | true",
            "OvertakeModeDeployment           | S12_OvertakeModeAttack           | track.flag               | GREEN            | VSC",
            "RadioGrainingTelemetryCrossCheck | S13_RadioGrainingCrossCheck      | tire.carcass_temp        | 104.999          | 105",
            "RadioGrainingTelemetryCrossCheck | S13_RadioGrainingCrossCheck      | telemetry.lap_delta      | 0.45             | 0.451",
            "RadioGrainingTelemetryCrossCheck | S13_RadioGrainingCrossCheck      | tire.wear                | 69.999           | 70",
            "RadioGrainingTelemetryCrossCheck | S13_RadioGrainingCrossCheck      | radio.tag                | GRAINING         | NONE",
            "ERSBatteryHarvestMode            | S14_ERSBatterySuperClip          | ers.battery_pct          | 22               | 22.001",
            "ERSBatteryHarvestMode            | S14_ERSBatterySuperClip          | race.gap_behind          | 2.2              | 2.199",
            "ERSBatteryHarvestMode            | S14_ERSBatterySuperClip          | track.flag               | GREEN            | RED"
    })
    void eachConditionDecidesItsRule(String rule, String scenario, String field,
                                     String firing, String silent) {
        RaceStateContext state = setup(scenario);

        assertTrue(fires(rule, state.withOverrides(Map.of(field, parse(firing)))));
        assertFalse(fires(rule, state.withOverrides(Map.of(field, parse(silent)))));
    }

    @Test
    void wetCrossoverAlsoFiresOnRadioPlusSectorLossAlone() {
        RaceStateContext damp = setup("BASELINE").withOverrides(
                Map.of("radio.tag", "RAIN_HEAVY", "telemetry.sector_loss_sec", 1.8));

        assertTrue(fires("WetCrossoverToIntermediates", damp));
        assertFalse(fires("WetCrossoverToIntermediates",
                damp.withOverrides(Map.of("telemetry.sector_loss_sec", 1.799))));
        assertFalse(fires("WetCrossoverToIntermediates", damp.withOverrides(Map.of("radio.tag", "NONE"))));
    }

    private static Object parse(String text) {
        if (text.equals("true") || text.equals("false")) {
            return Boolean.valueOf(text);
        }
        return Character.isDigit(text.charAt(0)) ? (Object) Double.valueOf(text) : text;
    }
}
