package com.turbologic.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight, thread-safe Gemini REST client built directly on Java 21's standard library
 * {@link HttpClient} and Jackson JSON (bundled with Javalin), with zero heavy AI frameworks.
 *
 * <p>Handles missing API keys, network timeouts, HTTP 429 rate-limit backoff, HTTP 5xx errors,
 * and malformed JSON payloads gracefully by returning structured failure {@link GeminiResponse}
 * records so callers automatically engage deterministic local fallbacks.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * {@code config}, {@code httpClient}, and {@code objectMapper} are immutable/thread-safe
 * {@code private final} collaborators. The HTTP 429 cooldown deadline is stored in an
 * {@link AtomicLong}, allowing lock-free concurrent calls from multiple worker or API threads.
 */
public final class GeminiGateway {

    private static final int HTTP_OK = 200;
    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final double DEFAULT_TEMPERATURE = 0.1;
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 128;

    private final GeminiConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final AtomicLong rateLimitUntilEpochMs = new AtomicLong(0L);

    /**
     * Constructs a {@code GeminiGateway} using environment configuration
     * ({@code GEMINI_API_KEY} and {@code GEMINI_MODEL}).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Gateway is ready for immediate use; if {@code GEMINI_API_KEY}
     * is absent, calls fail fast with {@code statusCode == 0} without network I/O.
     */
    public GeminiGateway() {
        this(GeminiConfig.fromEnvironment());
    }

    /**
     * Constructs a {@code GeminiGateway} with an explicit {@link GeminiConfig}.
     *
     * <p><b>Preconditions:</b> {@code config != null}.
     * <p><b>Postconditions:</b> Uses a dedicated Java 21 {@link HttpClient} configured with
     * {@code config.requestTimeout()}.
     *
     * @param config immutable Gemini configuration
     * @throws NullPointerException if {@code config} is null
     */
    public GeminiGateway(GeminiConfig config) {
        this(config, HttpClient.newBuilder()
                .connectTimeout(Objects.requireNonNull(config, "config must not be null").requestTimeout())
                .build());
    }

    /**
     * Constructs a {@code GeminiGateway} with explicit configuration and {@link HttpClient}.
     *
     * <p><b>Preconditions:</b> {@code config != null} and {@code httpClient != null}.
     * <p><b>Postconditions:</b> Stores immutable collaborators for thread-safe REST requests.
     *
     * @param config     immutable Gemini configuration
     * @param httpClient pre-configured Java standard {@link HttpClient}
     * @throws NullPointerException if {@code config} or {@code httpClient} is null
     */
    public GeminiGateway(GeminiConfig config, HttpClient httpClient) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Returns this gateway's immutable {@link GeminiConfig}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the non-null configuration supplied at construction.
     *
     * @return immutable {@link GeminiConfig}
     */
    public GeminiConfig getConfig() {
        return config;
    }

    /**
     * Reports whether remote Gemini calls are currently eligible (API key configured and
     * not currently inside an HTTP 429 rate-limit cooldown window).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} if an API key is present and cooldown has elapsed.
     *
     * @return {@code true} when remote inference can be attempted
     */
    public boolean isRemoteAvailable() {
        return config.hasApiKey() && System.currentTimeMillis() >= rateLimitUntilEpochMs.get();
    }

    /**
     * Sends a single prompt to the configured Gemini {@code generateContent} endpoint and
     * returns a structured {@link GeminiResponse}. Never throws checked or network exceptions.
     *
     * <p><b>Preconditions:</b> {@code prompt} is non-null and non-blank.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>If {@code !config.hasApiKey()}, returns failure immediately with {@code statusCode == 0}
     *       and makes zero network calls.</li>
     *   <li>If inside an HTTP 429 cooldown window, returns failure immediately with {@code statusCode == 429}
     *       and makes zero network calls.</li>
     *   <li>On HTTP 200 with valid candidate text, returns {@link GeminiResponse#ok(String, long)}.</li>
     *   <li>On HTTP 429, activates {@code config.rateLimitCooldown()} and returns failure with {@code statusCode == 429}.</li>
     *   <li>On any other HTTP error, malformed JSON, timeout, or I/O failure, returns a structured failure response.</li>
     * </ul>
     *
     * @param prompt text prompt to submit to Gemini
     * @return immutable {@link GeminiResponse}
     * @throws NullPointerException     if {@code prompt} is null
     * @throws IllegalArgumentException if {@code prompt} is blank
     */
    public GeminiResponse generateText(String prompt) {
        Objects.requireNonNull(prompt, "prompt must not be null");
        if (prompt.isBlank()) {
            throw new IllegalArgumentException("prompt must not be blank");
        }

        if (!config.hasApiKey()) {
            return GeminiResponse.failure(0, 0L, "GEMINI_API_KEY not configured");
        }

        long nowMs = System.currentTimeMillis();
        if (nowMs < rateLimitUntilEpochMs.get()) {
            return GeminiResponse.failure(
                    HTTP_TOO_MANY_REQUESTS, 0L, "Rate-limit cooldown active after HTTP 429");
        }

        long startNanos = System.nanoTime();
        try {
            String requestBody = buildRequestJson(prompt);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(config.buildGenerateContentUri())
                    .timeout(config.requestTimeout())
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", config.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = elapsedMillis(startNanos);

            if (response.statusCode() == HTTP_TOO_MANY_REQUESTS) {
                Duration cooldown = config.rateLimitCooldown();
                if (!cooldown.isZero()) {
                    rateLimitUntilEpochMs.set(System.currentTimeMillis() + cooldown.toMillis());
                }
                return GeminiResponse.failure(
                        HTTP_TOO_MANY_REQUESTS, latencyMs, "Gemini API rate limit exceeded (HTTP 429)");
            }

            if (response.statusCode() != HTTP_OK) {
                return GeminiResponse.failure(
                        response.statusCode(), latencyMs, "Gemini API returned HTTP " + response.statusCode());
            }

            String extractedText = parseCandidateText(response.body());
            if (extractedText.isEmpty()) {
                return GeminiResponse.failure(
                        HTTP_OK, latencyMs, "Gemini response contained no candidate text");
            }
            return GeminiResponse.ok(extractedText, latencyMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return GeminiResponse.failure(0, elapsedMillis(startNanos), "Gemini request interrupted");
        } catch (IOException ex) {
            return GeminiResponse.failure(0, elapsedMillis(startNanos), "Gemini I/O error: " + ex.getMessage());
        } catch (RuntimeException ex) {
            return GeminiResponse.failure(0, elapsedMillis(startNanos), "Gemini client error: " + ex.getMessage());
        }
    }

    private String buildRequestJson(String prompt) throws IOException {
        Map<String, Object> payload = Map.of(
                "contents", List.of(
                        Map.of("parts", List.of(Map.of("text", prompt)))
                ),
                "generationConfig", Map.of(
                        "temperature", DEFAULT_TEMPERATURE,
                        "maxOutputTokens", DEFAULT_MAX_OUTPUT_TOKENS
                )
        );
        return objectMapper.writeValueAsString(payload);
    }

    private String parseCandidateText(String jsonBody) throws IOException {
        if (jsonBody == null || jsonBody.isBlank()) {
            return "";
        }
        JsonNode root = objectMapper.readTree(jsonBody);
        JsonNode candidates = root.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            return "";
        }
        JsonNode parts = candidates.get(0).path("content").path("parts");
        if (!parts.isArray() || parts.isEmpty()) {
            return "";
        }
        StringBuilder combined = new StringBuilder();
        for (JsonNode part : parts) {
            JsonNode textNode = part.path("text");
            if (textNode.isTextual()) {
                if (!combined.isEmpty()) {
                    combined.append('\n');
                }
                combined.append(textNode.asText());
            }
        }
        return combined.toString().trim();
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
