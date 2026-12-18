package com.turbologic.core;

import com.turbologic.model.EventLog;
import com.turbologic.model.RaceStateContext;
import com.turbologic.model.TelemetryRecord;
import com.turbologic.shared.EvaluationReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Whitebox tests: they use reflection to reach the private representation of the three ADTs.
 *
 * Equivalence Partitions:
 *   - corrupted rep: illegal value, missing field, illegal lap, null reference, laps out of order
 * Boundary Values:
 *   - the 4 physical bounds, each broken by the smallest step used in RaceStateContextTest
 * Rep-Exposure Attacks:
 *   - every instance field must be private and final
 *   - replace the private rep by reflection; assert checkRep() must catch it on the next call
 */
class RepExposureTest {

    private final RaceStateContext state = RaceStateContext.fromMap(TelemetryFixtures.baseline());

    /** Overwrites a private field, bypassing every check in the class. */
    private static void corrupt(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(classes = {RaceStateContext.class, TelemetryRecord.class, EventLog.class})
    void everyInstanceFieldIsPrivateAndFinal(Class<?> adt) {
        assertTrue(Modifier.isFinal(adt.getModifiers()));
        for (Field field : adt.getDeclaredFields()) {
            if (!field.isSynthetic()) {
                assertTrue(Modifier.isPrivate(field.getModifiers()), field.getName());
                assertTrue(Modifier.isFinal(field.getModifiers()), field.getName());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"tire.wear, -0.001", "tire.wear, 100.001", "tire.pressure_psi, -0.001",
            "fuel.kg, -0.001", "ers.battery_pct, -0.001", "ers.battery_pct, 100.001"})
    void checkRepCatchesEachBrokenPhysicalBound(String path, double illegal) {
        Map<String, Object> broken = new HashMap<>(state.asMap());
        broken.put(path, illegal);
        corrupt(state, "fields", broken);

        assertThrows(AssertionError.class, () -> state.get("track.flag"));
        assertThrows(AssertionError.class, state::asMap);
    }

    @Test
    void checkRepCatchesAMissingField() {
        Map<String, Object> broken = new HashMap<>(state.asMap());
        broken.remove("radio.tag");
        corrupt(state, "fields", broken);

        assertThrows(AssertionError.class, () -> state.get("tire.wear"));
    }

    @Test
    void checkRepCatchesACorruptedTelemetryRecord() {
        TelemetryRecord badLap = new TelemetryRecord("CAR_1", 1, state);
        TelemetryRecord badState = new TelemetryRecord("CAR_1", 1, state);
        corrupt(badLap, "lap", 0);
        corrupt(badState, "state", null);

        assertThrows(AssertionError.class, badLap::getCarId);
        assertThrows(AssertionError.class, badState::getLap);
    }

    @Test
    void checkRepCatchesLapsOutOfOrder() {
        EventLog log = EventLog.empty()
                .append(new TelemetryRecord("CAR_1", 1, state), EvaluationReport.empty())
                .append(new TelemetryRecord("CAR_1", 2, state), EvaluationReport.empty());
        List<EventLog.Entry> reversed = new ArrayList<>(log.entries());
        Collections.reverse(reversed);
        corrupt(log, "entries", reversed);

        assertThrows(AssertionError.class, log::size);
    }

    @Test
    void sharedStateStaysEqualAfterBeingLogged() {
        Map<String, Object> source = new HashMap<>(state.asMap());
        TelemetryRecord record = new TelemetryRecord("CAR_1", 1, RaceStateContext.fromMap(source));
        EventLog log = EventLog.empty().append(record, EvaluationReport.empty());

        source.replaceAll((path, value) -> null);

        assertEquals(state, log.entries().get(0).telemetry().getState());
    }
}
