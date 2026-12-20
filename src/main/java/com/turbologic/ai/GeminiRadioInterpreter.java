package com.turbologic.ai;

import com.turbologic.shared.RadioInterpretation;
import com.turbologic.shared.RadioInterpreter;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Start-hook AI implementation of {@link RadioInterpreter} that classifies raw driver radio
 * transcripts into canonical TurboLogic {@code radio.tag} tokens via {@link GeminiGateway},
 * with automatic deterministic local fallback when {@code GEMINI_API_KEY} is missing, offline,
 * rate-limited (HTTP 429), or returns malformed output.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * Delegates network calls to the thread-safe {@link GeminiGateway} and holds only immutable
 * constants plus an {@link AtomicLong} diagnostic counter. Safe to share across Javalin HTTP
 * handlers and concurrent car worker threads.
 */
public final class GeminiRadioInterpreter implements RadioInterpreter {

    /** Ordered list of canonical {@code radio.tag} tokens recognized by TurboDSL rules. */
    public static final List<String> CANONICAL_TAGS = List.of(
            "PUNCTURE",
            "VIBRATION_SEVERE",
            "RAIN_HEAVY",
            "GRAINING",
            "TYRE_DEG",
            "TRAFFIC",
            "NONE"
    );

    private static final Set<String> CANONICAL_TAG_SET = Set.copyOf(CANONICAL_TAGS);

    private final GeminiGateway gateway;
    private final AtomicLong remoteCallCount = new AtomicLong(0L);

    /**
     * Constructs a {@code GeminiRadioInterpreter} backed by the default environment-configured
     * {@link GeminiGateway}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Ready for immediate use; automatically falls back locally when
     * {@code GEMINI_API_KEY} is absent.
     */
    public GeminiRadioInterpreter() {
        this(new GeminiGateway());
    }

    /**
     * Constructs a {@code GeminiRadioInterpreter} backed by an explicit {@link GeminiGateway}.
     *
     * <p><b>Preconditions:</b> {@code gateway != null}.
     * <p><b>Postconditions:</b> Uses {@code gateway} for event-triggered radio classification.
     *
     * @param gateway lightweight Gemini REST gateway
     * @throws NullPointerException if {@code gateway} is null
     */
    public GeminiRadioInterpreter(GeminiGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway must not be null");
    }

    /**
     * Interprets unstructured driver radio text into a canonical {@code radio.tag} using
     * current car telemetry as context, automatically falling back to deterministic local
     * classification if Gemini is unavailable or returns an unrecognized response.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code rawRadioText != null}.</li>
     *   <li>{@code telemetrySnapshot != null} and contains flat dotted telemetry entries.</li>
     * </ul>
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link RadioInterpretation} whose {@code extractedTag()}
     *       is always a member of {@link #CANONICAL_TAGS}, {@code source()} is {@code "GEMINI"}
     *       or {@code "FALLBACK"}, and {@code latencyMs() >= 0}.</li>
     *   <li>Blank {@code rawRadioText} resolves immediately to {@code "NONE"} with {@code "FALLBACK"}
     *       and makes zero remote HTTP calls.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param rawRadioText      raw driver radio message text
     * @param telemetrySnapshot flat dotted telemetry snapshot providing situational context
     * @return immutable {@link RadioInterpretation}
     * @throws NullPointerException if {@code rawRadioText} or {@code telemetrySnapshot} is null
     */
    @Override
    public RadioInterpretation interpret(String rawRadioText, Map<String, Object> telemetrySnapshot) {
        Objects.requireNonNull(rawRadioText, "rawRadioText must not be null");
        Objects.requireNonNull(telemetrySnapshot, "telemetrySnapshot must not be null");

        if (rawRadioText.isBlank()) {
            return new RadioInterpretation(rawRadioText, "NONE", "FALLBACK", 0L);
        }

        long startNanos = System.nanoTime();
        if (gateway.isRemoteAvailable()) {
            remoteCallCount.incrementAndGet();
            String prompt = buildPrompt(rawRadioText, telemetrySnapshot);
            GeminiResponse response = gateway.generateText(prompt);
            if (response.success()) {
                String parsedTag = extractCanonicalTag(response.text());
                if (parsedTag != null) {
                    return new RadioInterpretation(rawRadioText, parsedTag, "GEMINI", response.latencyMs());
                }
            }
        }

        String fallbackTag = classifyLocally(rawRadioText, telemetrySnapshot);
        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new RadioInterpretation(rawRadioText, fallbackTag, "FALLBACK", elapsedMs);
    }

    /**
     * Returns the total number of remote Gemini HTTP attempts made by this interpreter.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is {@code >= 0}.
     *
     * @return remote attempt counter
     */
    public long getRemoteCallCount() {
        return remoteCallCount.get();
    }

    private static String buildPrompt(String rawRadioText, Map<String, Object> telemetry) {
        Object pressure = telemetry.getOrDefault("tire.pressure_psi", "unknown");
        Object wear = telemetry.getOrDefault("tire.wear", "unknown");
        Object wetness = telemetry.getOrDefault("track.wetness", "unknown");
        Object compound = telemetry.getOrDefault("tire.compound", "unknown");

        return "You are an F1 race engineer telemetry classifier.\n"
                + "Classify the driver radio message into EXACTLY ONE token from this list:\n"
                + "PUNCTURE, VIBRATION_SEVERE, RAIN_HEAVY, GRAINING, TYRE_DEG, TRAFFIC, NONE\n"
                + "Respond with ONLY the single uppercase token and nothing else.\n"
                + "Telemetry context: compound=" + compound
                + ", wear=" + wear
                + "%, pressure_psi=" + pressure
                + ", wetness=" + wetness + "%.\n"
                + "Driver radio: \"" + rawRadioText.trim() + "\"";
    }

    private static String extractCanonicalTag(String modelText) {
        if (modelText == null || modelText.isBlank()) {
            return null;
        }
        String normalized = modelText.trim().toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z_\\s]", " ")
                .trim();
        if (CANONICAL_TAG_SET.contains(normalized)) {
            return normalized;
        }
        String[] tokens = normalized.split("\\s+");
        for (String token : tokens) {
            if (CANONICAL_TAG_SET.contains(token)) {
                return token;
            }
        }
        return null;
    }

    private static String classifyLocally(String rawRadioText, Map<String, Object> telemetry) {
        String lower = rawRadioText.toLowerCase(Locale.ROOT);

        if (containsAny(lower, "puncture", "blowout", "flat tyre", "flat tire", "deflated", "losing pressure", "air loss")) {
            return "PUNCTURE";
        }
        if (containsAny(lower, "vibration", "vibrating", "shaking", "flat spot", "flatspot", "shudder")) {
            return "VIBRATION_SEVERE";
        }
        if (containsAny(lower, "graining", "grain", "marbles")) {
            return "GRAINING";
        }
        if (containsWord(lower, "rain")
                || containsWord(lower, "raining")
                || containsAny(lower, "pouring", "aquaplan", "standing water", "need inter", "wet track", "drizzle", "soaked")) {
            return "RAIN_HEAVY";
        }
        if (containsAny(lower, "no grip", "tyres are gone", "tires are gone", "tyres dead", "tires dead",
                "blister", "thermal cliff", "degradation", "sliding everywhere")) {
            return "TYRE_DEG";
        }
        if (containsAny(lower, "traffic", "dirty air", "blue flag", "stuck behind", "held up")) {
            return "TRAFFIC";
        }

        // Cross-check severe tyre pressure drop if driver reports generic "something broke / rear feels awful"
        Object pressureObj = telemetry.get("tire.pressure_psi");
        if (pressureObj instanceof Number num
                && Double.isFinite(num.doubleValue())
                && num.doubleValue() <= 17.5
                && containsAny(lower, "rear", "front", "broke", "damaged", "something wrong", "feels weird")) {
            return "PUNCTURE";
        }

        return "NONE";
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsWord(String haystack, String word) {
        int index = haystack.indexOf(word);
        while (index >= 0) {
            boolean leftBoundary = index == 0 || !Character.isLetter(haystack.charAt(index - 1));
            int end = index + word.length();
            boolean rightBoundary = end == haystack.length() || !Character.isLetter(haystack.charAt(end));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            index = haystack.indexOf(word, index + 1);
        }
        return false;
    }
}
