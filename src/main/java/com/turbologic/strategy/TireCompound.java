package com.turbologic.strategy;

import java.util.Locale;
import java.util.Objects;

/**
 * Canonical 2026 FIA Formula 1 tyre compounds modeled by {@link RecursivePitPlanner}.
 *
 * <p>Enum constant names match the locked {@code tire.compound} telemetry string values
 * defined in the TurboLogic 26-field schema ({@code SOFT}, {@code MEDIUM}, {@code HARD},
 * {@code INTERMEDIATE}, {@code WET}).
 */
public enum TireCompound {

    SOFT(true, 4.6, 0.00, 0.022),
    MEDIUM(true, 3.1, 0.55, 0.018),
    HARD(true, 2.0, 1.15, 0.014),
    INTERMEDIATE(false, 3.4, 3.80, 0.020),
    WET(false, 2.6, 6.20, 0.016);

    private final boolean dry;
    private final double baseWearPerLap;
    private final double baseLapDeltaSec;
    private final double wearPacePenaltyFactor;

    TireCompound(boolean dry, double baseWearPerLap, double baseLapDeltaSec, double wearPacePenaltyFactor) {
        this.dry = dry;
        this.baseWearPerLap = baseWearPerLap;
        this.baseLapDeltaSec = baseLapDeltaSec;
        this.wearPacePenaltyFactor = wearPacePenaltyFactor;
    }

    /**
     * Reports whether this compound is a dry-weather slick compound subject to the
     * FIA mandatory two-compound rule.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} for {@code SOFT}, {@code MEDIUM}, and {@code HARD};
     * returns {@code false} for {@code INTERMEDIATE} and {@code WET}.
     *
     * @return {@code true} if this compound is a dry slick compound
     */
    public boolean isDry() {
        return dry;
    }

    /**
     * Returns the baseline percentage points of tyre wear accrued per racing lap on this compound.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is strictly greater than {@code 0.0}.
     *
     * @return baseline wear rate in percentage points per lap
     */
    public double baseWearPerLap() {
        return baseWearPerLap;
    }

    /**
     * Returns the fresh-tyre lap-time offset in seconds relative to a fresh {@code SOFT} baseline.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is greater than or equal to {@code 0.0}.
     *
     * @return fresh-tyre lap-time delta in seconds
     */
    public double baseLapDeltaSec() {
        return baseLapDeltaSec;
    }

    /**
     * Returns the linear lap-time degradation factor in seconds per percentage point of wear
     * prior to the thermal wear cliff.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is strictly greater than {@code 0.0}.
     *
     * @return lap-time penalty factor in seconds per wear percentage point
     */
    public double wearPacePenaltyFactor() {
        return wearPacePenaltyFactor;
    }

    /**
     * Parses a canonical telemetry {@code tire.compound} string into its {@code TireCompound} enum value.
     *
     * <p><b>Preconditions:</b> {@code rawCompound} is non-null and matches (case-insensitively, ignoring
     * leading/trailing whitespace) one of {@code SOFT}, {@code MEDIUM}, {@code HARD},
     * {@code INTERMEDIATE}, or {@code WET}.
     * <p><b>Postconditions:</b> Returns the matching non-null {@code TireCompound}.
     *
     * @param rawCompound raw compound string from a telemetry snapshot
     * @return matching {@code TireCompound} constant
     * @throws NullPointerException     if {@code rawCompound} is null
     * @throws IllegalArgumentException if {@code rawCompound} is blank or not a recognized compound
     */
    public static TireCompound fromTelemetryValue(String rawCompound) {
        Objects.requireNonNull(rawCompound, "rawCompound must not be null");
        String normalized = rawCompound.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("tire.compound must not be blank");
        }
        try {
            return TireCompound.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported tire.compound value: " + rawCompound, ex);
        }
    }
}
