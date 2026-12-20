package com.turbologic.model;

import com.turbologic.shared.EvaluationReport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable, append-only history of evaluated laps.
 *
 * <p>{@link #append} returns a new log and leaves the original unchanged, so a log can be
 * shared between threads without locking.
 */
public final class EventLog {

    /**
     * One logged event: the telemetry of a lap and the rule engine's report on it.
     *
     * <p><b>Preconditions:</b> both components are non-null.
     * <p><b>Postconditions:</b> the entry is immutable, because both components are.
     *
     * @param telemetry the lap that was evaluated
     * @param report    the result of evaluating it
     */
    public record Entry(TelemetryRecord telemetry, EvaluationReport report) {
        /**
         * Validates both components.
         *
         * <p><b>Preconditions:</b> both components are non-null.
         * <p><b>Postconditions:</b> the entry holds exactly the given components.
         *
         * @throws IllegalArgumentException if either component is null
         */
        public Entry {
            if (telemetry == null || report == null) {
                throw new IllegalArgumentException("telemetry and report must not be null");
            }
        }
    }

    // Abstraction Function (AF):
    //   AF(entries) = the history of evaluated laps, where entries.get(i) is the i-th event logged.
    // Representation Invariant (RI):
    //   - entries != null and contains no nulls
    //   - for each car, lap numbers are strictly increasing in log order
    // Safety from Rep Exposure:
    //   - entries is private, final, and made unmodifiable by List.copyOf
    //   - Entry, TelemetryRecord, and EvaluationReport are all immutable
    //   - append builds a new list and never changes the existing one

    private static final EventLog EMPTY = new EventLog(List.of());

    private final List<Entry> entries;

    private EventLog(List<Entry> entries) {
        this.entries = List.copyOf(entries);
        assert checkRep();
    }

    /**
     * Returns a log with no events.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result has size 0.
     *
     * @return the empty log
     */
    public static EventLog empty() {
        return EMPTY;
    }

    /**
     * Returns a new log with one more event at the end.
     *
     * <p><b>Preconditions:</b> both arguments are non-null, and the lap is later than every lap
     * already logged for the same car.
     * <p><b>Postconditions:</b> the result holds this log's entries followed by the new one;
     * this log is unchanged.
     *
     * @param telemetry the lap that was evaluated
     * @param report    the result of evaluating it
     * @return a new log containing the extra event
     * @throws IllegalArgumentException if an argument is null or the lap is not later than the
     *                                  car's last logged lap
     */
    public EventLog append(TelemetryRecord telemetry, EvaluationReport report) {
        assert checkRep();
        Entry entry = new Entry(telemetry, report);
        List<Entry> history = entriesForCar(telemetry.getCarId());
        if (!history.isEmpty()) {
            int lastLap = history.get(history.size() - 1).telemetry().getLap();
            if (telemetry.getLap() <= lastLap) {
                throw new IllegalArgumentException("Lap " + telemetry.getLap() + " for car "
                        + telemetry.getCarId() + " must come after logged lap " + lastLap);
            }
        }
        List<Entry> extended = new ArrayList<>(entries);
        extended.add(entry);
        EventLog result = new EventLog(extended);
        assert checkRep();
        return result;
    }

    /**
     * Returns every event in the order it was logged.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the returned list is unmodifiable.
     *
     * @return all entries, oldest first
     */
    public List<Entry> entries() {
        assert checkRep();
        List<Entry> result = entries;
        assert checkRep();
        return result;
    }

    /**
     * Returns the events of one car in lap order.
     *
     * <p><b>Preconditions:</b> {@code carId} is non-null.
     * <p><b>Postconditions:</b> the returned list is unmodifiable, and empty if the car is unknown.
     *
     * @param carId identifier of the car
     * @return that car's entries, earliest lap first
     * @throws IllegalArgumentException if {@code carId} is null
     */
    public List<Entry> entriesForCar(String carId) {
        assert checkRep();
        if (carId == null) {
            throw new IllegalArgumentException("carId must not be null");
        }
        List<Entry> result = entries.stream()
                .filter(entry -> entry.telemetry().getCarId().equals(carId))
                .toList();
        assert checkRep();
        return result;
    }

    /**
     * Returns the number of logged events.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is at least 0.
     *
     * @return the number of entries
     */
    public int size() {
        assert checkRep();
        int result = entries.size();
        assert checkRep();
        return result;
    }

    private boolean checkRep() {
        if (entries == null) {
            return false;
        }
        Map<String, Integer> lastLapByCar = new HashMap<>();
        for (Entry entry : entries) {
            if (entry == null) {
                return false;
            }
            int lap = entry.telemetry().getLap();
            Integer previous = lastLapByCar.put(entry.telemetry().getCarId(), lap);
            if (previous != null && lap <= previous) {
                return false;
            }
        }
        return true;
    }
}
