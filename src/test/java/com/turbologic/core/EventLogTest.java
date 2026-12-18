package com.turbologic.core;

import com.turbologic.model.EventLog;
import com.turbologic.model.RaceStateContext;
import com.turbologic.model.TelemetryRecord;
import com.turbologic.shared.EvaluationReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - log size: empty, one entry, many entries
 *   - cars: one car, interleaved cars, unknown car
 *   - appended lap: later, repeated, earlier
 * Boundary Values:
 *   - next lap = last lap + 1 (legal) and = last lap (illegal)
 * Rep-Exposure Attacks:
 *   - mutate the lists returned by entries() and entriesForCar()
 *   - append to a log and check that the original is unchanged
 */
class EventLogTest {

    private static final EvaluationReport REPORT = EvaluationReport.empty();
    private final RaceStateContext state = RaceStateContext.fromMap(TelemetryFixtures.baseline());

    private TelemetryRecord lap(String carId, int lap) {
        return new TelemetryRecord(carId, lap, state);
    }

    @Test
    void emptyLogHasNoEntries() {
        assertEquals(0, EventLog.empty().size());
        assertTrue(EventLog.empty().entries().isEmpty());
        assertTrue(EventLog.empty().entriesForCar("CAR_1").isEmpty());
    }

    @Test
    void appendKeepsOrderAndLeavesTheOriginalUnchanged() {
        EventLog one = EventLog.empty().append(lap("CAR_1", 1), REPORT);
        EventLog two = one.append(lap("CAR_1", 2), REPORT);

        assertEquals(0, EventLog.empty().size());
        assertEquals(1, one.size());
        assertEquals(List.of(new EventLog.Entry(lap("CAR_1", 1), REPORT),
                new EventLog.Entry(lap("CAR_1", 2), REPORT)), two.entries());
    }

    @Test
    void lapsMustIncreaseForEachCar() {
        EventLog log = EventLog.empty().append(lap("CAR_1", 5), REPORT);

        assertThrows(IllegalArgumentException.class, () -> log.append(lap("CAR_1", 5), REPORT));
        assertThrows(IllegalArgumentException.class, () -> log.append(lap("CAR_1", 4), REPORT));
        assertEquals(2, log.append(lap("CAR_1", 6), REPORT).size());
    }

    @Test
    void carsAreTrackedIndependently() {
        EventLog log = EventLog.empty()
                .append(lap("CAR_1", 5), REPORT)
                .append(lap("CAR_2", 3), REPORT)
                .append(lap("CAR_1", 6), REPORT);

        assertEquals(List.of(5, 6), log.entriesForCar("CAR_1").stream()
                .map(entry -> entry.telemetry().getLap()).toList());
        assertEquals(1, log.entriesForCar("CAR_2").size());
        assertTrue(log.entriesForCar("CAR_3").isEmpty());
    }

    @Test
    void rejectsNullArguments() {
        assertThrows(IllegalArgumentException.class, () -> EventLog.empty().append(null, REPORT));
        assertThrows(IllegalArgumentException.class, () -> EventLog.empty().append(lap("CAR_1", 1), null));
        assertThrows(IllegalArgumentException.class, () -> EventLog.empty().entriesForCar(null));
    }

    @Test
    void returnedListsCannotBeMutated() {
        EventLog log = EventLog.empty().append(lap("CAR_1", 1), REPORT);

        assertThrows(UnsupportedOperationException.class, () -> log.entries().clear());
        assertThrows(UnsupportedOperationException.class, () -> log.entriesForCar("CAR_1").clear());
        assertEquals(1, log.size());
    }
}
