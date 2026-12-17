package com.turbologic.shared;

import java.util.Objects;

/**
 * Immutable DTO representing an approved race-engineer radio call emitted during
 * TurboDSL rule evaluation.
 *
 * <p><b>Preconditions:</b> {@code ruleType}, {@code ruleName}, and {@code message} must be non-null.
 * <p><b>Postconditions:</b> All fields are immutable and non-null.
 *
 * @param ruleType rule category that emitted the radio call ({@code "SAFETY"} or {@code "STRATEGY"})
 * @param priority integer priority of the emitting rule
 * @param ruleName name of the emitting TurboDSL rule
 * @param message  radio script text to transmit to the driver
 */
public record RadioMessageRecord(
        String ruleType,
        int priority,
        String ruleName,
        String message
) {
    /**
     * Compact constructor enforcing non-null invariants on all reference components.
     *
     * <p><b>Preconditions:</b> {@code ruleType}, {@code ruleName}, and {@code message} are non-null.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code RadioMessageRecord}.
     *
     * @throws NullPointerException if {@code ruleType}, {@code ruleName}, or {@code message} is null
     */
    public RadioMessageRecord {
        Objects.requireNonNull(ruleType, "ruleType must not be null");
        Objects.requireNonNull(ruleName, "ruleName must not be null");
        Objects.requireNonNull(message, "message must not be null");
    }
}
