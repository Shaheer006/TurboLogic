package com.turbologic.core;

import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.TurboEvaluationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - input shape: nested, flat dotted, same path supplied both ways
 *   - fields: all present, one missing, unknown extra, unknown override
 *   - values: legal, out of range, wrong type, null, not finite
 * Boundary Values:
 *   - tire.wear, ers.battery_pct, and track.wetness at 0 and 100 and just outside
 *   - tire.pressure_psi and fuel.kg at 0 and just below
 *   - fuel.burn_per_lap at 0 (illegal) and just above; integer fields at 0 and -1
 * Rep-Exposure Attacks:
 *   - mutate the source map and its nested maps after construction
 *   - mutate the map returned by asMap()
 */
class RaceStateContextTest {

    private final RaceStateContext baseline = RaceStateContext.fromMap(TelemetryFixtures.baseline());

    @Test
    void nestedAndFlatInputsGiveEqualSnapshots() {
        RaceStateContext fromFlat = RaceStateContext.fromMap(new HashMap<>(baseline.asMap()));

        assertEquals(26, baseline.asMap().size());
        assertEquals(baseline, fromFlat);
        assertEquals(baseline.hashCode(), fromFlat.hashCode());
    }

    @Test
    void valuesAreNormalizedToTheirDeclaredTypes() {
        assertEquals(35.0, baseline.get("tire.wear")); // the JSON holds the integer 35
        assertEquals(20, baseline.get("race.laps_left"));
        assertEquals(true, baseline.get("track.pit_open"));
        assertEquals("GREEN", baseline.get("track.flag"));
        assertEquals(7, baseline.withOverrides(Map.of("race.laps_left", 7.0)).get("race.laps_left"));
    }

    @Test
    void everyCanonicalScenarioIsALegalState() {
        assertEquals(14, TelemetryFixtures.scenarios().size());
        for (Map<String, Object> scenario : TelemetryFixtures.scenarios()) {
            baseline.withOverrides(TelemetryFixtures.asMap(scenario.get("overrides")));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "tire.wear, 0.0", "tire.wear, 100.0",
            "ers.battery_pct, 0.0", "ers.battery_pct, 100.0",
            "track.wetness, 0.0", "track.wetness, 100.0",
            "tire.pressure_psi, 0.0", "fuel.kg, 0.0", "fuel.burn_per_lap, 0.001"
    })
    void acceptsDecimalsOnTheBoundary(String path, double value) {
        assertEquals(value, baseline.withOverrides(Map.of(path, value)).get(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"race.laps_left", "tire.stint_cap", "tire.laps_on_set", "tire.dry_compounds_used"})
    void integerFieldsAcceptZeroAndRejectMinusOne(String path) {
        assertEquals(0, baseline.withOverrides(Map.of(path, 0)).get(path));
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of(path, -1)));
    }

    @ParameterizedTest
    @CsvSource({
            "tire.wear, -0.001", "tire.wear, 100.001",
            "ers.battery_pct, -0.001", "ers.battery_pct, 100.001",
            "track.wetness, -0.001", "track.wetness, 100.001",
            "tire.pressure_psi, -0.001", "fuel.kg, -0.001", "fuel.burn_per_lap, 0.0",
            "race.laps_left, 2.5", "tire.wear, NaN", "race.gap_ahead, Infinity"
    })
    void rejectsIllegalNumbers(String path, double value) {
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of(path, value)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"track.flag", "tire.compound", "radio.tag", "tire.wear", "track.pit_open"})
    void rejectsNullValues(String path) {
        Map<String, Object> source = new HashMap<>(baseline.asMap());
        source.put(path, null);

        assertThrows(IllegalArgumentException.class, () -> RaceStateContext.fromMap(source));
    }

    @Test
    void rejectsWrongTypesAndUnknownEnumValues() {
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of("tire.wear", "50")));
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of("track.pit_open", 1)));
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of("track.flag", "PURPLE")));
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of("tire.compound", "soft")));
    }

    @Test
    void everyFieldIsRequired() {
        for (String path : baseline.asMap().keySet()) {
            Map<String, Object> source = new HashMap<>(baseline.asMap());
            source.remove(path);

            TurboEvaluationException error = assertThrows(TurboEvaluationException.class,
                    () -> RaceStateContext.fromMap(source));
            assertTrue(error.getMessage().contains(path));
        }
    }

    @Test
    void unknownPathsAreIgnoredInSnapshotsButRejectedElsewhere() {
        Map<String, Object> source = new HashMap<>(baseline.asMap());
        source.put("tyre.wear", 99.0);

        assertEquals(baseline, RaceStateContext.fromMap(source));
        assertThrows(TurboEvaluationException.class, () -> baseline.get("tyre.wear"));
        assertThrows(IllegalArgumentException.class, () -> baseline.withOverrides(Map.of("tyre.wear", 99.0)));
    }

    @Test
    void rejectsNullMapAndDuplicatePaths() {
        Map<String, Object> duplicated = TelemetryFixtures.baseline();
        duplicated.put("tire.wear", 80.0); // already present as tire -> wear

        assertThrows(IllegalArgumentException.class, () -> RaceStateContext.fromMap(null));
        assertThrows(IllegalArgumentException.class, () -> RaceStateContext.fromMap(duplicated));
    }

    @Test
    void withOverridesLeavesTheOriginalUnchanged() {
        RaceStateContext worn = baseline.withOverrides(Map.of("tire", Map.of("wear", 68)));

        assertEquals(68.0, worn.get("tire.wear"));
        assertEquals(35.0, baseline.get("tire.wear"));
        assertNotEquals(baseline, worn);
    }

    @Test
    void mutatingTheSourceMapsDoesNotReachTheSnapshot() {
        Map<String, Object> source = TelemetryFixtures.baseline();
        RaceStateContext context = RaceStateContext.fromMap(source);

        TelemetryFixtures.asMap(source.get("tire")).put("wear", -500.0);
        source.clear();

        assertEquals(baseline, context);
    }

    @Test
    void returnedMapCannotBeMutated() {
        Map<String, Object> view = baseline.asMap();

        assertThrows(UnsupportedOperationException.class, () -> view.put("tire.wear", 1.0));
        assertThrows(UnsupportedOperationException.class, view::clear);
        assertThrows(UnsupportedOperationException.class,
                () -> view.entrySet().iterator().next().setValue(false));
    }
}
