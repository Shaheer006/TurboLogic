package com.turbologic.strategy;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable multi-lap pit-window strategy projection returned by {@link RecursivePitPlanner}.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code plannedStops != null} and contains no null elements.</li>
 *   <li>{@code projectedTotalTimeSeconds >= 0.0}, {@code 0.0 <= projectedFinalTireWearPct <= 100.0},
 *       and {@code projectedRemainingFuelKg >= 0.0}, all finite.</li>
 *   <li>{@code horizonLapsEvaluated >= 0} and {@code statesExplored >= 1}.</li>
 *   <li>{@code summary != null} and not blank.</li>
 * </ul>
 * <p><b>Postconditions:</b>
 * <ul>
 *   <li>{@code plannedStops} is defensively copied via {@link List#copyOf(java.util.Collection)},
 *       guaranteeing complete immutability and zero representation exposure.</li>
 * </ul>
 *
 * @param plannedStops                ordered list of planned pit stops across the lookahead horizon
 * @param projectedTotalTimeSeconds   projected cumulative race time in seconds over the evaluated horizon
 * @param projectedFinalTireWearPct   projected tyre wear percentage at the end of the horizon
 * @param projectedRemainingFuelKg    projected fuel remaining in kilograms at the end of the horizon
 * @param fuelSavingRequired          {@code true} if lift-and-coast fuel saving is needed to protect the 1.2 kg FIA reserve
 * @param twoCompoundCompliant        {@code true} if the strategy satisfies FIA dry two-compound compliance
 * @param horizonLapsEvaluated        number of future laps simulated in this plan
 * @param statesExplored              total recursive states visited while computing this plan
 * @param summary                     human-readable pit-wall operational summary
 */
public record PitWindowPlan(
        List<PitStopDecision> plannedStops,
        double projectedTotalTimeSeconds,
        double projectedFinalTireWearPct,
        double projectedRemainingFuelKg,
        boolean fuelSavingRequired,
        boolean twoCompoundCompliant,
        int horizonLapsEvaluated,
        int statesExplored,
        String summary
) {
    /**
     * Compact constructor enforcing defensive copying and domain invariants.
     *
     * <p><b>Preconditions:</b> All parameters satisfy the preconditions documented on {@link PitWindowPlan}.
     * <p><b>Postconditions:</b> {@code plannedStops} is an unmodifiable defensive copy and all fields
     * satisfy physical and structural bounds.
     *
     * @throws NullPointerException     if {@code plannedStops}, any element of {@code plannedStops},
     *                                  or {@code summary} is null
     * @throws IllegalArgumentException if any numeric bound is violated or {@code summary} is blank
     */
    public PitWindowPlan {
        plannedStops = List.copyOf(Objects.requireNonNull(plannedStops, "plannedStops must not be null"));
        Objects.requireNonNull(summary, "summary must not be null");
        if (!Double.isFinite(projectedTotalTimeSeconds) || projectedTotalTimeSeconds < 0.0) {
            throw new IllegalArgumentException(
                    "projectedTotalTimeSeconds must be finite and >= 0.0, got: " + projectedTotalTimeSeconds);
        }
        if (!Double.isFinite(projectedFinalTireWearPct)
                || projectedFinalTireWearPct < 0.0
                || projectedFinalTireWearPct > 100.0) {
            throw new IllegalArgumentException(
                    "projectedFinalTireWearPct must be finite in [0.0, 100.0], got: " + projectedFinalTireWearPct);
        }
        if (!Double.isFinite(projectedRemainingFuelKg) || projectedRemainingFuelKg < 0.0) {
            throw new IllegalArgumentException(
                    "projectedRemainingFuelKg must be finite and >= 0.0, got: " + projectedRemainingFuelKg);
        }
        if (horizonLapsEvaluated < 0) {
            throw new IllegalArgumentException("horizonLapsEvaluated must be >= 0, got: " + horizonLapsEvaluated);
        }
        if (statesExplored < 1) {
            throw new IllegalArgumentException("statesExplored must be >= 1, got: " + statesExplored);
        }
        if (summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
    }

    /**
     * Returns the earliest scheduled pit stop in this plan, if any stop is planned.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@link Optional#empty()} if {@code plannedStops} is empty;
     * otherwise returns {@code Optional.of(plannedStops.get(0))}.
     *
     * @return an {@link Optional} containing the next planned pit stop, or empty for a stay-out plan
     */
    public Optional<PitStopDecision> nextScheduledStop() {
        return plannedStops.isEmpty() ? Optional.empty() : Optional.of(plannedStops.get(0));
    }
}
