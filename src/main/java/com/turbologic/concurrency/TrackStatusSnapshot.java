package com.turbologic.concurrency;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of live circuit and race-control track conditions for Silverstone.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code flag} is non-null and one of {@code GREEN}, {@code VSC}, {@code SC}, or {@code RED}.</li>
 *   <li>{@code 0.0 <= wetness <= 100.0} and finite.</li>
 *   <li>{@code circuit} is non-null and non-blank.</li>
 * </ul>
 * <p><b>Postconditions:</b> All components are validated, normalized, and immutable.
 *
 * @param flag    current FIA track flag ({@code "GREEN"}, {@code "VSC"}, {@code "SC"}, or {@code "RED"})
 * @param pitOpen {@code true} if the pit lane is currently open
 * @param wetness surface wetness percentage in {@code [0.0, 100.0]}
 * @param lowGrip {@code true} when surface grip requires low-grip aero/boost restrictions
 * @param circuit circuit name (default {@code "Silverstone"})
 */
public record TrackStatusSnapshot(
        String flag,
        boolean pitOpen,
        double wetness,
        boolean lowGrip,
        String circuit
) {
    private static final Set<String> VALID_FLAGS = Set.of("GREEN", "VSC", "SC", "RED");

    /**
     * Compact constructor validating flag, wetness bounds, and circuit name.
     *
     * <p><b>Preconditions:</b> {@code flag} is a valid FIA flag, {@code wetness} is finite in
     * {@code [0.0, 100.0]}, and {@code circuit} is non-null and non-blank.
     * <p><b>Postconditions:</b> {@code flag} is normalized to uppercase and all fields are immutable.
     *
     * @throws NullPointerException     if {@code flag} or {@code circuit} is null
     * @throws IllegalArgumentException if {@code flag} is unsupported, {@code wetness} is outside
     *                                  {@code [0.0, 100.0]}, or {@code circuit} is blank
     */
    public TrackStatusSnapshot {
        Objects.requireNonNull(flag, "flag must not be null");
        Objects.requireNonNull(circuit, "circuit must not be null");
        flag = flag.trim().toUpperCase(Locale.ROOT);
        if (!VALID_FLAGS.contains(flag)) {
            throw new IllegalArgumentException("Unsupported track flag: " + flag);
        }
        if (!Double.isFinite(wetness) || wetness < 0.0 || wetness > 100.0) {
            throw new IllegalArgumentException("wetness must be finite in [0.0, 100.0], got: " + wetness);
        }
        if (circuit.isBlank()) {
            throw new IllegalArgumentException("circuit must not be blank");
        }
    }

    /**
     * Returns the default dry green-flag track status for Silverstone.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code TrackStatusSnapshot("GREEN", true, 0.0, false, "Silverstone")}.
     *
     * @return default Silverstone track status snapshot
     */
    public static TrackStatusSnapshot silverstoneDefault() {
        return new TrackStatusSnapshot("GREEN", true, 0.0, false, "Silverstone");
    }
}
