package com.turbologic.concurrency;

import java.util.Objects;

/**
 * Immutable race-control event entry recorded in {@link RaceControlStore}'s bounded event log.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code sequenceNumber >= 1} and {@code timestampEpochMs >= 0}.</li>
 *   <li>{@code carId}, {@code category}, and {@code message} are non-null and non-blank.</li>
 * </ul>
 * <p><b>Postconditions:</b> All fields are immutable and validated.
 *
 * @param sequenceNumber   strictly increasing event sequence ID assigned by {@link RaceControlStore}
 * @param timestampEpochMs epoch timestamp in milliseconds when the event was recorded
 * @param carId            car identifier associated with the event, or {@code "RACE_CONTROL"}
 * @param category         event classification (e.g., {@code "SAFETY_VETO"}, {@code "PIT_CALL"},
 *                         {@code "RADIO"}, {@code "SCENARIO"}, {@code "ADVISOR"})
 * @param message          concise human-readable description of the event
 */
public record RaceEventRecord(
        long sequenceNumber,
        long timestampEpochMs,
        String carId,
        String category,
        String message
) {
    /**
     * Compact constructor enforcing sequence, timestamp, and non-blank text invariants.
     *
     * <p><b>Preconditions:</b> {@code sequenceNumber >= 1}, {@code timestampEpochMs >= 0},
     * and {@code carId}, {@code category}, {@code message} are non-null and non-blank.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code RaceEventRecord}.
     *
     * @throws NullPointerException     if {@code carId}, {@code category}, or {@code message} is null
     * @throws IllegalArgumentException if {@code sequenceNumber < 1}, {@code timestampEpochMs < 0},
     *                                  or any string field is blank
     */
    public RaceEventRecord {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(message, "message must not be null");
        if (sequenceNumber < 1L) {
            throw new IllegalArgumentException("sequenceNumber must be >= 1, got: " + sequenceNumber);
        }
        if (timestampEpochMs < 0L) {
            throw new IllegalArgumentException("timestampEpochMs must be >= 0, got: " + timestampEpochMs);
        }
        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }
        if (category.isBlank()) {
            throw new IllegalArgumentException("category must not be blank");
        }
        if (message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }
}
