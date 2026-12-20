package com.turbologic.ai;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Immutable configuration for TurboLogic's lightweight Gemini REST gateway.
 *
 * <p>Reads {@code GEMINI_API_KEY} and {@code GEMINI_MODEL} (defaulting to
 * {@value #DEFAULT_MODEL}) from environment variables so models and credentials
 * can be swapped without code changes.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code apiKey} is non-null (empty string indicates offline fallback mode).</li>
 *   <li>{@code model} and {@code endpointBase} are non-null and non-blank.</li>
 *   <li>{@code requestTimeout} is non-null and strictly positive.</li>
 *   <li>{@code rateLimitCooldown} is non-null and non-negative.</li>
 * </ul>
 * <p><b>Postconditions:</b> All string fields are trimmed and immutable.
 *
 * @param apiKey            Google AI Studio API key (or {@code ""} when unconfigured)
 * @param model             Gemini model identifier (default {@code "gemini-3.5-flash-lite"})
 * @param endpointBase      base REST URL before {@code /<model>:generateContent}
 * @param requestTimeout    per-request HTTP timeout duration ({@code > 0})
 * @param rateLimitCooldown cooldown period after an HTTP 429 response ({@code >= 0})
 */
public record GeminiConfig(
        String apiKey,
        String model,
        String endpointBase,
        Duration requestTimeout,
        Duration rateLimitCooldown
) {
    /** Environment variable holding the Google AI Studio API key. */
    public static final String ENV_API_KEY = "GEMINI_API_KEY";

    /** Environment variable overriding the Gemini model ID. */
    public static final String ENV_MODEL = "GEMINI_MODEL";

    /** Default Gemini model specified in the TurboLogic stack contract. */
    public static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";

    /** Default Google Generative Language API v1beta models endpoint base. */
    public static final String DEFAULT_ENDPOINT_BASE =
            "https://generativelanguage.googleapis.com/v1beta/models";

    /** Default per-request HTTP timeout. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(6);

    /** Default backoff cooldown after receiving HTTP 429 Too Many Requests. */
    public static final Duration DEFAULT_RATE_LIMIT_COOLDOWN = Duration.ofSeconds(30);

    /**
     * Compact constructor enforcing non-null, non-blank, and positive-duration invariants.
     *
     * <p><b>Preconditions:</b> All parameters satisfy the bounds documented on {@link GeminiConfig}.
     * <p><b>Postconditions:</b> Produces a validated immutable {@code GeminiConfig}.
     *
     * @throws NullPointerException     if any parameter is null
     * @throws IllegalArgumentException if {@code model} or {@code endpointBase} is blank,
     *                                  {@code requestTimeout <= 0}, or {@code rateLimitCooldown < 0}
     */
    public GeminiConfig {
        Objects.requireNonNull(apiKey, "apiKey must not be null");
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(endpointBase, "endpointBase must not be null");
        Objects.requireNonNull(requestTimeout, "requestTimeout must not be null");
        Objects.requireNonNull(rateLimitCooldown, "rateLimitCooldown must not be null");

        apiKey = apiKey.trim();
        model = model.trim();
        endpointBase = stripTrailingSlash(endpointBase.trim());

        if (model.isEmpty()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (endpointBase.isEmpty()) {
            throw new IllegalArgumentException("endpointBase must not be blank");
        }
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("requestTimeout must be strictly positive, got: " + requestTimeout);
        }
        if (rateLimitCooldown.isNegative()) {
            throw new IllegalArgumentException("rateLimitCooldown must be non-negative, got: " + rateLimitCooldown);
        }
    }

    /**
     * Loads a {@code GeminiConfig} from {@code GEMINI_API_KEY} and {@code GEMINI_MODEL}
     * environment variables, defaulting to {@value #DEFAULT_MODEL} when {@code GEMINI_MODEL}
     * is absent or blank.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a valid immutable {@code GeminiConfig}; if
     * {@code GEMINI_API_KEY} is absent, {@link #hasApiKey()} returns {@code false}.
     *
     * @return environment-backed {@code GeminiConfig}
     */
    public static GeminiConfig fromEnvironment() {
        return fromEnvironmentValues(System.getenv(ENV_API_KEY), System.getenv(ENV_MODEL));
    }

    /**
     * Constructs a {@code GeminiConfig} from raw environment-style values, normalizing
     * {@code null} or blank values cleanly.
     *
     * <p><b>Preconditions:</b> None (nullable raw strings accepted).
     * <p><b>Postconditions:</b> Blank {@code rawModel} defaults to {@value #DEFAULT_MODEL};
     * null {@code rawApiKey} becomes {@code ""}.
     *
     * @param rawApiKey raw API key value (may be null or blank)
     * @param rawModel  raw model identifier (may be null or blank)
     * @return validated immutable {@code GeminiConfig}
     */
    public static GeminiConfig fromEnvironmentValues(String rawApiKey, String rawModel) {
        String key = rawApiKey == null ? "" : rawApiKey.trim();
        String resolvedModel = (rawModel == null || rawModel.isBlank()) ? DEFAULT_MODEL : rawModel.trim();
        return new GeminiConfig(
                key,
                resolvedModel,
                DEFAULT_ENDPOINT_BASE,
                DEFAULT_TIMEOUT,
                DEFAULT_RATE_LIMIT_COOLDOWN
        );
    }

    /**
     * Returns an offline fallback-only configuration with an empty API key.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code hasApiKey() == false} and {@code model().equals(DEFAULT_MODEL)}.
     *
     * @return offline {@code GeminiConfig}
     */
    public static GeminiConfig offlineFallbackOnly() {
        return fromEnvironmentValues("", DEFAULT_MODEL);
    }

    /**
     * Reports whether a non-blank Gemini API key is configured.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code !apiKey().isEmpty()}.
     *
     * @return {@code true} when remote Gemini calls are permitted
     */
    public boolean hasApiKey() {
        return !apiKey.isEmpty();
    }

    /**
     * Builds the target {@code generateContent} endpoint {@link URI} for the configured model.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code URI.create(endpointBase + "/" + model + ":generateContent")}
     * without embedding credentials in the URL.
     *
     * @return Gemini {@code generateContent} endpoint URI
     */
    public URI buildGenerateContentUri() {
        return URI.create(endpointBase + "/" + model + ":generateContent");
    }

    private static String stripTrailingSlash(String url) {
        String current = url;
        while (current.endsWith("/")) {
            current = current.substring(0, current.length() - 1);
        }
        return current;
    }
}
