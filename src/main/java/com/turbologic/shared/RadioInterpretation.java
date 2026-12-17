package com.turbologic.shared;

import java.util.Objects;

/**
 * Immutable DTO returned by {@link RadioInterpreter#interpret(String, java.util.Map)},
 * capturing the structured {@code radio.tag} extracted from raw driver radio audio/text.
 *
 * <p>Canonical {@code source} values are {@code "GEMINI"} and {@code "FALLBACK"}.
 *
 * <p><b>Preconditions:</b> {@code rawText}, {@code extractedTag}, and {@code source} are non-null,
 * and {@code latencyMs >= 0}.
 * <p><b>Postconditions:</b> All fields are immutable and satisfy non-null and non-negative latency bounds.
 *
 * @param rawText      original unstructured driver radio transcript
 * @param extractedTag canonical {@code radio.tag} value (e.g., {@code "NONE"}, {@code "PUNCTURE"},
 *                     {@code "RAIN_HEAVY"}, {@code "GRAINING"})
 * @param source       interpreter provenance ({@code "GEMINI"} or {@code "FALLBACK"})
 * @param latencyMs    elapsed interpretation latency in milliseconds ({@code >= 0})
 */
public record RadioInterpretation(
        String rawText,
        String extractedTag,
        String source,
        long latencyMs
) {
    /**
     * Compact constructor enforcing non-null strings and non-negative latency.
     *
     * <p><b>Preconditions:</b> {@code rawText}, {@code extractedTag}, and {@code source} are non-null;
     * {@code latencyMs >= 0}.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code RadioInterpretation}.
     *
     * @throws NullPointerException     if any string parameter is null
     * @throws IllegalArgumentException if {@code latencyMs < 0}
     */
    public RadioInterpretation {
        Objects.requireNonNull(rawText, "rawText must not be null");
        Objects.requireNonNull(extractedTag, "extractedTag must not be null");
        Objects.requireNonNull(source, "source must not be null");
        if (latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must be >= 0, got: " + latencyMs);
        }
    }
}
