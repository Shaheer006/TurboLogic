package com.turbologic.shared;

import java.util.Objects;

/**
 * Immutable DTO returned by {@link StrategyAdvisor#advise(String, java.util.Map, String)},
 * representing an optional AI tactical proposal evaluated prior to TurboDSL safety guardrails.
 *
 * <p><b>Preconditions:</b> {@code recommendedAction}, {@code rationale}, and {@code source}
 * are non-null, and {@code latencyMs >= 0}.
 * <p><b>Postconditions:</b> All fields are immutable and satisfy non-null and non-negative latency bounds.
 *
 * @param enabled           {@code true} if the middle strategy advisor hook was active; {@code false} when bypassed
 * @param recommendedAction concise tactical action suggestion (or empty/neutral string when disabled)
 * @param rationale         short explanation justifying the tactical recommendation
 * @param source            advisor provenance (for example, {@code "GEMINI"}, {@code "FALLBACK"}, or {@code "DISABLED"})
 * @param latencyMs         elapsed inference latency in milliseconds ({@code >= 0})
 */
public record AdvisorProposal(
        boolean enabled,
        String recommendedAction,
        String rationale,
        String source,
        long latencyMs
) {
    /**
     * Compact constructor enforcing non-null strings and non-negative latency.
     *
     * <p><b>Preconditions:</b> {@code recommendedAction}, {@code rationale}, and {@code source} are non-null;
     * {@code latencyMs >= 0}.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code AdvisorProposal}.
     *
     * @throws NullPointerException     if any string parameter is null
     * @throws IllegalArgumentException if {@code latencyMs < 0}
     */
    public AdvisorProposal {
        Objects.requireNonNull(recommendedAction, "recommendedAction must not be null");
        Objects.requireNonNull(rationale, "rationale must not be null");
        Objects.requireNonNull(source, "source must not be null");
        if (latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must be >= 0, got: " + latencyMs);
        }
    }
}
