package com.turbologic.ai;

import java.util.Objects;

/**
 * Immutable outcome returned by {@link GeminiGateway#generateText(String)} capturing
 * either a parsed Gemini candidate response or a structured offline/HTTP failure reason.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code text} and {@code errorReason} are non-null.</li>
 *   <li>{@code statusCode >= 0} and {@code latencyMs >= 0}.</li>
 * </ul>
 * <p><b>Postconditions:</b> All fields are validated and immutable.
 *
 * @param success     {@code true} when Gemini returned HTTP 200 with non-blank candidate text
 * @param text        extracted trimmed candidate text (empty string on failure)
 * @param statusCode  HTTP status code returned by Gemini, or {@code 0} when skipped/network-failed
 * @param latencyMs   elapsed round-trip duration in milliseconds ({@code >= 0})
 * @param errorReason diagnostic failure reason (empty string on success)
 */
public record GeminiResponse(
        boolean success,
        String text,
        int statusCode,
        long latencyMs,
        String errorReason
) {
    /**
     * Compact constructor validating non-null strings and non-negative numeric fields.
     *
     * <p><b>Preconditions:</b> {@code text != null}, {@code errorReason != null},
     * {@code statusCode >= 0}, and {@code latencyMs >= 0}.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code GeminiResponse}.
     *
     * @throws NullPointerException     if {@code text} or {@code errorReason} is null
     * @throws IllegalArgumentException if {@code statusCode < 0} or {@code latencyMs < 0}
     */
    public GeminiResponse {
        Objects.requireNonNull(text, "text must not be null");
        Objects.requireNonNull(errorReason, "errorReason must not be null");
        if (statusCode < 0) {
            throw new IllegalArgumentException("statusCode must be >= 0, got: " + statusCode);
        }
        if (latencyMs < 0L) {
            throw new IllegalArgumentException("latencyMs must be >= 0, got: " + latencyMs);
        }
    }

    /**
     * Creates a successful {@code GeminiResponse}.
     *
     * <p><b>Preconditions:</b> {@code text} is non-null and non-blank; {@code latencyMs >= 0}.
     * <p><b>Postconditions:</b> {@code success() == true}, {@code statusCode() == 200}, and {@code errorReason().isEmpty()}.
     *
     * @param text      trimmed response text from Gemini
     * @param latencyMs elapsed latency in milliseconds
     * @return successful {@code GeminiResponse}
     */
    public static GeminiResponse ok(String text, long latencyMs) {
        return new GeminiResponse(true, text.trim(), 200, latencyMs, "");
    }

    /**
     * Creates a failed or skipped {@code GeminiResponse} triggering downstream local fallback.
     *
     * <p><b>Preconditions:</b> {@code statusCode >= 0}, {@code latencyMs >= 0}, and {@code errorReason != null}.
     * <p><b>Postconditions:</b> {@code success() == false} and {@code text().isEmpty()}.
     *
     * @param statusCode  HTTP status code, or {@code 0} when offline/unconfigured
     * @param latencyMs   elapsed duration in milliseconds
     * @param errorReason concise reason explaining why remote inference did not succeed
     * @return failed {@code GeminiResponse}
     */
    public static GeminiResponse failure(int statusCode, long latencyMs, String errorReason) {
        return new GeminiResponse(false, "", statusCode, latencyMs, errorReason);
    }
}
