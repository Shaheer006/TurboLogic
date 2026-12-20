package com.turbologic.model;

import java.util.Objects;

/**
 * Immutable record of which car, on which lap, produced a {@link RaceStateContext}.
 */
public final class TelemetryRecord {

    // Abstraction Function (AF):
    //   AF(carId, lap, state) = "car carId completed lap number lap in condition state".
    // Representation Invariant (RI):
    //   - carId != null and is not blank
    //   - lap >= 1
    //   - state != null
    // Safety from Rep Exposure:
    //   - all fields are private and final
    //   - String, int, and RaceStateContext are immutable, so sharing them is safe

    private final String carId;
    private final int lap;
    private final RaceStateContext state;

    /**
     * Creates a record for one car on one lap.
     *
     * <p><b>Preconditions:</b> {@code carId} is non-blank, {@code lap >= 1}, {@code state != null}.
     * <p><b>Postconditions:</b> the getters return exactly the given values.
     *
     * @param carId identifier of the car
     * @param lap   1-based lap number
     * @param state telemetry snapshot for that lap
     * @throws IllegalArgumentException if any precondition is violated
     */
    public TelemetryRecord(String carId, int lap, RaceStateContext state) {
        if (carId == null || carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be null or blank");
        }
        if (lap < 1) {
            throw new IllegalArgumentException("lap must be >= 1, got: " + lap);
        }
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        this.carId = carId;
        this.lap = lap;
        this.state = state;
        assert checkRep();
    }

    /**
     * Returns the car identifier.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is non-blank.
     *
     * @return the car identifier
     */
    public String getCarId() {
        assert checkRep();
        String result = carId;
        assert checkRep();
        return result;
    }

    /**
     * Returns the lap number.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is at least 1.
     *
     * @return the 1-based lap number
     */
    public int getLap() {
        assert checkRep();
        int result = lap;
        assert checkRep();
        return result;
    }

    /**
     * Returns the telemetry snapshot.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is non-null and immutable.
     *
     * @return the snapshot for this lap
     */
    public RaceStateContext getState() {
        assert checkRep();
        RaceStateContext result = state;
        assert checkRep();
        return result;
    }

    /**
     * Compares two records by value.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> returns true iff {@code other} has an equal car, lap, and state.
     *
     * @param other object to compare with
     * @return whether the two are equal
     */
    @Override
    public boolean equals(Object other) {
        assert checkRep();
        boolean result = other instanceof TelemetryRecord that
                && lap == that.lap && carId.equals(that.carId) && state.equals(that.state);
        assert checkRep();
        return result;
    }

    /**
     * Returns a hash code consistent with {@link #equals(Object)}.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> equal records have equal hash codes.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        assert checkRep();
        int result = Objects.hash(carId, lap, state);
        assert checkRep();
        return result;
    }

    /**
     * Returns a readable form of this record.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> returns a non-null string.
     *
     * @return text form of this record
     */
    @Override
    public String toString() {
        assert checkRep();
        String result = "TelemetryRecord[car=" + carId + ", lap=" + lap + ", " + state + "]";
        assert checkRep();
        return result;
    }

    private boolean checkRep() {
        return carId != null && !carId.isBlank() && lap >= 1 && state != null;
    }
}
