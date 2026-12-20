package com.turbologic.strategy;

import java.util.Objects;

/**
 * Immutable specification of a single planned pit stop within a {@link PitWindowPlan}.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code lapNumber >= 1}.</li>
 *   <li>{@code targetCompound != null}.</li>
 *   <li>{@code reason != null} and not blank.</li>
 *   <li>{@code 0.0 <= projectedWearAtPit <= 100.0} and finite.</li>
 * </ul>
 * <p><b>Postconditions:</b> All components are validated and immutable.
 *
 * @param lapNumber          1-based race lap on which the car boxes at lap end
 * @param targetCompound     fresh tyre compound fitted during this pit stop
 * @param reason             structured operational reason code (e.g., {@code MANDATORY_STINT_CAP},
 *                           {@code MANDATORY_TWO_COMPOUND}, {@code SC_CHEAP_WINDOW},
 *                           {@code HIGH_WEAR_WINDOW}, {@code OPTIMAL_PACE_WINDOW})
 * @param projectedWearAtPit projected tyre wear percentage when entering the pit lane
 */
public record PitStopDecision(
        int lapNumber,
        TireCompound targetCompound,
        String reason,
        double projectedWearAtPit
) {
    /**
     * Compact constructor enforcing non-null and domain-bound preconditions.
     *
     * <p><b>Preconditions:</b> {@code lapNumber >= 1}, {@code targetCompound != null},
     * {@code reason} is non-null and non-blank, and {@code projectedWearAtPit} is finite in {@code [0.0, 100.0]}.
     * <p><b>Postconditions:</b> Produces an immutable {@code PitStopDecision}.
     *
     * @throws NullPointerException     if {@code targetCompound} or {@code reason} is null
     * @throws IllegalArgumentException if {@code lapNumber < 1}, {@code reason} is blank,
     *                                  or {@code projectedWearAtPit} is outside {@code [0.0, 100.0]}
     */
    public PitStopDecision {
        Objects.requireNonNull(targetCompound, "targetCompound must not be null");
        Objects.requireNonNull(reason, "reason must not be null");
        if (lapNumber < 1) {
            throw new IllegalArgumentException("lapNumber must be >= 1, got: " + lapNumber);
        }
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        if (!Double.isFinite(projectedWearAtPit) || projectedWearAtPit < 0.0 || projectedWearAtPit > 100.0) {
            throw new IllegalArgumentException(
                    "projectedWearAtPit must be finite in [0.0, 100.0], got: " + projectedWearAtPit);
        }
    }
}
