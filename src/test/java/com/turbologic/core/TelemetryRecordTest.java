package com.turbologic.core;

import com.turbologic.model.RaceStateContext;
import com.turbologic.model.TelemetryRecord;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/*
 * Equivalence Partitions:
 *   - carId: normal, null, empty, blank; state: present, null
 *   - equality: same values, and a difference in each field
 * Boundary Values:
 *   - lap 1 (first legal), 0 and -1 (illegal)
 * Rep-Exposure Attacks:
 *   - mutate the map behind the state, and the map reached through getState()
 */
class TelemetryRecordTest {

    private final RaceStateContext state = RaceStateContext.fromMap(TelemetryFixtures.baseline());

    @Test
    void gettersReturnTheConstructorValues() {
        TelemetryRecord record = new TelemetryRecord("CAR_1", 1, state);

        assertEquals("CAR_1", record.getCarId());
        assertEquals(1, record.getLap());
        assertEquals(state, record.getState());
    }

    @Test
    void rejectsIllegalArguments() {
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord(null, 1, state));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord("", 1, state));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord("  ", 1, state));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord("CAR_1", 0, state));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord("CAR_1", -1, state));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryRecord("CAR_1", 1, null));
    }

    @Test
    void equalityIsByValue() {
        TelemetryRecord record = new TelemetryRecord("CAR_1", 5, state);
        TelemetryRecord same = new TelemetryRecord("CAR_1", 5,
                RaceStateContext.fromMap(TelemetryFixtures.baseline()));

        assertEquals(record, same);
        assertEquals(record.hashCode(), same.hashCode());
        assertNotEquals(record, new TelemetryRecord("CAR_2", 5, state));
        assertNotEquals(record, new TelemetryRecord("CAR_1", 6, state));
        assertNotEquals(record, new TelemetryRecord("CAR_1", 5, state.withOverrides(Map.of("tire.wear", 90))));
    }

    @Test
    void stateCannotBeMutatedFromOutside() {
        Map<String, Object> source = TelemetryFixtures.baseline();
        TelemetryRecord record = new TelemetryRecord("CAR_1", 1, RaceStateContext.fromMap(source));

        source.clear();

        assertEquals(state, record.getState());
        assertThrows(UnsupportedOperationException.class,
                () -> record.getState().asMap().put("tire.wear", 1.0));
    }
}
