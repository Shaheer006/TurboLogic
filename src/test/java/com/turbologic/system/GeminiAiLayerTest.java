package com.turbologic.system;

import com.sun.net.httpserver.HttpServer;
import com.turbologic.ai.GeminiConfig;
import com.turbologic.ai.GeminiGateway;
import com.turbologic.ai.GeminiRadioInterpreter;
import com.turbologic.ai.GeminiResponse;
import com.turbologic.ai.GeminiStrategyAdvisor;
import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.RadioInterpretation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Comprehensive JUnit 5 verification suite for TurboLogic's lightweight Gemini AI layer
 * ({@link GeminiConfig}, {@link GeminiGateway}, {@link GeminiRadioInterpreter}, and
 * {@link GeminiStrategyAdvisor}) running 100% offline in CI using loopback {@link HttpServer}
 * mocks without requiring a live {@code GEMINI_API_KEY}.
 *
 * <p><b>Testing Strategy (SE314 Verification Matrix):</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>Gateway responses: unconfigured key (skip), HTTP 200 valid JSON, HTTP 429 rate-limit
 *           with cooldown backoff, HTTP 500 server error, HTTP 200 malformed/empty JSON, and
 *           unreachable offline socket.</li>
 *       <li>Start-hook {@link GeminiRadioInterpreter}: blank radio, deterministic offline fallback
 *           across all canonical tags ({@code PUNCTURE}, {@code VIBRATION_SEVERE}, {@code RAIN_HEAVY},
 *           {@code GRAINING}, {@code TYRE_DEG}, {@code TRAFFIC}, {@code NONE}), remote HTTP 200
 *           parsing, and fallback recovery on garbage output or HTTP 429.</li>
 *       <li>Middle-hook {@link GeminiStrategyAdvisor}: disabled bypass, live plug/unplug toggle
 *           ({@code false -> true -> false}), strict event-triggered caching across steady ticks vs.
 *           tactical event transitions, remote HTTP 200 parsing, and offline/429/malformed fallback.</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values:</b> empty/whitespace radio text, default model fallback
 *       ({@code gemini-3.5-flash-lite}), zero/negative timeout and cooldown bounds, blank
 *       {@code carId}/{@code prompt}, and {@code null} arguments.</li>
 *   <li><b>Non-Mutation / Safety Checks:</b> verifies neither {@code interpret(...)} nor
 *       {@code advise(...)} mutates caller-supplied telemetry maps and verifies API keys are sent
 *       via {@code x-goog-api-key} header rather than query parameters.</li>
 * </ul>
 */
class GeminiAiLayerTest {

    /**
     * Equivalence Partitions &amp; Boundary Values: verifies {@link GeminiConfig} env defaults,
     * credential-free URI construction, and invalid constructor boundaries.
     */
    @Test
    void geminiConfigEnforcesEnvironmentDefaultsAndPreconditionBoundaries() {
        GeminiConfig missingEnv = GeminiConfig.fromEnvironmentValues(null, "   ");
        assertFalse(missingEnv.hasApiKey());
        assertEquals(GeminiConfig.DEFAULT_MODEL, missingEnv.model());
        assertEquals("gemini-3.5-flash-lite", missingEnv.model());
        assertTrue(missingEnv.buildGenerateContentUri().toString().endsWith("/gemini-3.5-flash-lite:generateContent"));
        assertFalse(missingEnv.buildGenerateContentUri().toString().contains("key="));

        GeminiConfig custom = GeminiConfig.fromEnvironmentValues("  test-key-123  ", "  gemini-custom-flash  ");
        assertTrue(custom.hasApiKey());
        assertEquals("test-key-123", custom.apiKey());
        assertEquals("gemini-custom-flash", custom.model());

        GeminiConfig offline = GeminiConfig.offlineFallbackOnly();
        assertFalse(offline.hasApiKey());

        // Invalid constructor boundaries
        assertThrows(NullPointerException.class,
                () -> new GeminiConfig(null, "m", "http://localhost", Duration.ofSeconds(2), Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new GeminiConfig("k", "  ", "http://localhost", Duration.ofSeconds(2), Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new GeminiConfig("k", "m", "  ", Duration.ofSeconds(2), Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new GeminiConfig("k", "m", "http://localhost", Duration.ZERO, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new GeminiConfig("k", "m", "http://localhost", Duration.ofSeconds(-1), Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new GeminiConfig("k", "m", "http://localhost", Duration.ofSeconds(2), Duration.ofSeconds(-1)));
    }

    /**
     * Equivalence Partitions: tests real {@code java.net.http.HttpClient} requests inside
     * {@link GeminiGateway} across HTTP 200, HTTP 429 cooldown backoff, HTTP 500, malformed JSON,
     * missing API key, and unreachable offline endpoints.
     */
    @Test
    void geminiGatewayHandlesSuccessRateLimitCooldownServerErrorsAndMalformedPayloads() throws Exception {
        // 1. Missing API key fails fast with zero network I/O
        GeminiGateway unconfigured = new GeminiGateway(GeminiConfig.offlineFallbackOnly());
        assertFalse(unconfigured.isRemoteAvailable());
        GeminiResponse skipped = unconfigured.generateText("Classify radio");
        assertFalse(skipped.success());
        assertEquals(0, skipped.statusCode());
        assertThrows(IllegalArgumentException.class, () -> unconfigured.generateText("   "));
        assertThrows(NullPointerException.class, () -> unconfigured.generateText(null));

        // 2. Local stub HTTP server exercising real HttpClient roundtrips
        AtomicInteger statusCodeToServe = new AtomicInteger(200);
        AtomicReference<String> bodyToServe = new AtomicReference<>(geminiJson("PUNCTURE"));
        AtomicInteger serverHits = new AtomicInteger(0);
        AtomicReference<String> observedHeaderKey = new AtomicReference<>();

        HttpServer server = startStubServer(statusCodeToServe, bodyToServe, serverHits, observedHeaderKey);
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models";
            GeminiConfig cfg = new GeminiConfig(
                    "demo-key-xyz",
                    GeminiConfig.DEFAULT_MODEL,
                    baseUrl,
                    Duration.ofSeconds(3),
                    Duration.ofSeconds(10)
            );
            GeminiGateway gateway = new GeminiGateway(cfg);

            // HTTP 200 valid response
            GeminiResponse ok = gateway.generateText("Rear tyre punctured!");
            assertTrue(ok.success());
            assertEquals(200, ok.statusCode());
            assertEquals("PUNCTURE", ok.text());
            assertEquals("demo-key-xyz", observedHeaderKey.get(), "API key must be passed in x-goog-api-key header");
            assertEquals(1, serverHits.get());

            // HTTP 500 server error -> structured failure (no cooldown)
            statusCodeToServe.set(500);
            bodyToServe.set("{\"error\":\"internal\"}");
            GeminiResponse err500 = gateway.generateText("Test 500");
            assertFalse(err500.success());
            assertEquals(500, err500.statusCode());
            assertEquals(2, serverHits.get());

            // HTTP 200 with malformed JSON -> structured failure without uncaught exception
            statusCodeToServe.set(200);
            bodyToServe.set("{not-valid-json");
            GeminiResponse malformed = gateway.generateText("Test malformed");
            assertFalse(malformed.success());
            assertEquals(3, serverHits.get());

            // HTTP 429 rate limit -> failure AND engages cooldown so immediate retry skips HTTP
            statusCodeToServe.set(429);
            bodyToServe.set("{\"error\":\"quota exceeded\"}");
            GeminiResponse err429 = gateway.generateText("Test 429");
            assertFalse(err429.success());
            assertEquals(429, err429.statusCode());
            assertFalse(gateway.isRemoteAvailable(), "HTTP 429 must activate cooldown backoff");
            assertEquals(4, serverHits.get());

            GeminiResponse cooledDown = gateway.generateText("Immediate retry during cooldown");
            assertFalse(cooledDown.success());
            assertEquals(429, cooledDown.statusCode());
            assertEquals(4, serverHits.get(), "Cooldown must prevent hammering server after HTTP 429");
        } finally {
            server.stop(0);
        }

        // 3. Offline/closed port -> clean I/O failure with statusCode 0
        GeminiConfig offlinePortConfig = new GeminiConfig(
                "demo-key-xyz",
                GeminiConfig.DEFAULT_MODEL,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models",
                Duration.ofSeconds(2),
                Duration.ZERO
        );
        GeminiGateway unreachable = new GeminiGateway(offlinePortConfig);
        GeminiResponse ioFail = unreachable.generateText("Offline check");
        assertFalse(ioFail.success());
        assertEquals(0, ioFail.statusCode());
    }

    /**
     * Equivalence Partitions &amp; Boundary Values: tests {@link GeminiRadioInterpreter} offline
     * deterministic classification, blank text boundary, remote HTTP 200 parsing, malformed/429
     * fallback recovery, and telemetry map non-mutation.
     */
    @Test
    void radioInterpreterClassifiesLocallyAndRecoversCleanlyFromRemoteErrors() throws Exception {
        Map<String, Object> telemetry = baselineTelemetry();
        Map<String, Object> snapshotBefore = Map.copyOf(telemetry);

        // Offline deterministic fallback partition across canonical tags
        GeminiRadioInterpreter offlineInterpreter = new GeminiRadioInterpreter(
                new GeminiGateway(GeminiConfig.offlineFallbackOnly()));

        assertEquals("NONE", offlineInterpreter.interpret("", telemetry).extractedTag());
        assertEquals("NONE", offlineInterpreter.interpret("   ", telemetry).extractedTag());
        assertEquals("PUNCTURE", offlineInterpreter.interpret("Rear left puncture, flat tyre!", telemetry).extractedTag());
        assertEquals("VIBRATION_SEVERE", offlineInterpreter.interpret("Massive vibration after lockup!", telemetry).extractedTag());
        assertEquals("RAIN_HEAVY", offlineInterpreter.interpret("It's pouring rain at Maggotts, need inters!", telemetry).extractedTag());
        assertEquals("GRAINING", offlineInterpreter.interpret("Front right graining badly now", telemetry).extractedTag());
        assertEquals("TYRE_DEG", offlineInterpreter.interpret("My tyres are gone, zero grip!", telemetry).extractedTag());
        assertEquals("TRAFFIC", offlineInterpreter.interpret("Stuck behind Haas in dirty air, blue flags!", telemetry).extractedTag());
        assertEquals("NONE", offlineInterpreter.interpret("Copy, pace feels decent", telemetry).extractedTag());
        assertEquals(0L, offlineInterpreter.getRemoteCallCount());

        // Pressure-assisted puncture fusion fallback on ambiguous driver message
        Map<String, Object> lowPressure = baselineTelemetry();
        lowPressure.put("tire.pressure_psi", 16.0);
        RadioInterpretation fused = offlineInterpreter.interpret("Something broke on the rear, feels weird!", lowPressure);
        assertEquals("PUNCTURE", fused.extractedTag());
        assertEquals("FALLBACK", fused.source());

        // Non-mutation & null guards
        assertEquals(snapshotBefore, telemetry, "interpret(...) must not mutate caller telemetry map");
        assertThrows(NullPointerException.class, () -> offlineInterpreter.interpret(null, telemetry));
        assertThrows(NullPointerException.class, () -> offlineInterpreter.interpret("copy", null));

        // Live mock Gemini HTTP 200 vs. malformed tag vs. HTTP 429 fallback
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> body = new AtomicReference<>(geminiJson("RAIN_HEAVY"));
        AtomicInteger hits = new AtomicInteger(0);
        HttpServer server = startStubServer(status, body, hits, new AtomicReference<>());
        try {
            GeminiConfig cfg = new GeminiConfig(
                    "test-key",
                    GeminiConfig.DEFAULT_MODEL,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models",
                    Duration.ofSeconds(3),
                    Duration.ZERO
            );
            GeminiRadioInterpreter remoteInterpreter = new GeminiRadioInterpreter(new GeminiGateway(cfg));

            // Blank text never hits remote endpoint
            RadioInterpretation blank = remoteInterpreter.interpret("   ", telemetry);
            assertEquals("FALLBACK", blank.source());
            assertEquals("NONE", blank.extractedTag());
            assertEquals(0, hits.get());

            // Valid Gemini classification -> source = GEMINI
            RadioInterpretation remoteOk = remoteInterpreter.interpret("Heavy rain turn 6!", telemetry);
            assertEquals("GEMINI", remoteOk.source());
            assertEquals("RAIN_HEAVY", remoteOk.extractedTag());
            assertEquals(1, hits.get());

            // Malformed / unknown Gemini token -> falls back cleanly to local classifier
            body.set(geminiJson("UNRECOGNIZED_NONSENSE_TOKEN"));
            RadioInterpretation fallbackFromGarbage = remoteInterpreter.interpret("Front graining badly", telemetry);
            assertEquals("FALLBACK", fallbackFromGarbage.source());
            assertEquals("GRAINING", fallbackFromGarbage.extractedTag());

            // HTTP 429 -> falls back cleanly to local classifier
            status.set(429);
            body.set("{}");
            RadioInterpretation fallbackFrom429 = remoteInterpreter.interpret("Blowout on rear left!", telemetry);
            assertEquals("FALLBACK", fallbackFrom429.source());
            assertEquals("PUNCTURE", fallbackFrom429.extractedTag());
        } finally {
            server.stop(0);
        }
    }

    /**
     * Equivalence Partitions &amp; Boundary Values: tests {@link GeminiStrategyAdvisor} live toggling
     * on/off, strict event-triggered caching (never calling remote API per tick), remote HTTP 200
     * parsing, and deterministic offline/429/malformed fallback across race conditions.
     */
    @Test
    void strategyAdvisorSupportsLiveTogglingEventTriggeringAndFallbackResilience() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> body = new AtomicReference<>(
                geminiJson("ACTION: PROPOSE_UNDERCUT\nRATIONALE: Tyre wear rising with clean air pit exit."));
        AtomicInteger hits = new AtomicInteger(0);

        HttpServer server = startStubServer(status, body, hits, new AtomicReference<>());
        try {
            GeminiConfig cfg = new GeminiConfig(
                    "test-key",
                    GeminiConfig.DEFAULT_MODEL,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models",
                    Duration.ofSeconds(3),
                    Duration.ZERO
            );
            GeminiStrategyAdvisor advisor = new GeminiStrategyAdvisor(new GeminiGateway(cfg), false);
            Map<String, Object> telemetry = baselineTelemetry();
            Map<String, Object> before = Map.copyOf(telemetry);

            // 1. Disabled by default -> zero remote calls
            assertFalse(advisor.isEnabled());
            AdvisorProposal disabled = advisor.advise("CAR-01", telemetry, "NONE");
            assertFalse(disabled.enabled());
            assertEquals("DISABLED", disabled.source());
            assertEquals(0L, disabled.latencyMs());
            assertEquals(0, hits.get());

            // 2. Toggle ON -> strictly event-triggered across 10 identical steady-state ticks (1 remote call total!)
            advisor.setEnabled(true);
            assertTrue(advisor.isEnabled());
            AdvisorProposal first = advisor.advise("CAR-01", telemetry, "NONE");
            assertTrue(first.enabled());
            assertEquals("GEMINI", first.source());
            assertEquals("PROPOSE_UNDERCUT", first.recommendedAction());
            assertTrue(first.rationale().contains("clean air"));
            assertEquals(1, hits.get());

            for (int tick = 0; tick < 9; tick++) {
                AdvisorProposal steady = advisor.advise("CAR-01", telemetry, "NONE");
                assertTrue(steady.enabled());
                assertEquals("PROPOSE_UNDERCUT", steady.recommendedAction());
                assertEquals(0L, steady.latencyMs(), "Cached steady tick must avoid remote latency");
            }
            assertEquals(1, hits.get(), "Steady-state ticks must NEVER call Gemini per tick");

            // 3. New tactical event (track flag changes to SC) triggers remote call #2
            Map<String, Object> scTelemetry = baselineTelemetry();
            scTelemetry.put("track.flag", "SC");
            scTelemetry.put("tire.wear", 55.0);
            body.set(geminiJson("ACTION: SC_CHEAP_STOP\nRATIONALE: Safety Car halves pit loss on worn Mediums."));

            AdvisorProposal scAdvice = advisor.advise("CAR-01", scTelemetry, "NONE");
            assertEquals("GEMINI", scAdvice.source());
            assertEquals("SC_CHEAP_STOP", scAdvice.recommendedAction());
            assertEquals(2, hits.get());

            // 4. Malformed Gemini response -> seamlessly falls back to local tactical advisor
            Map<String, Object> fuelTight = baselineTelemetry();
            fuelTight.put("fuel.kg", 25.0);
            fuelTight.put("race.laps_left", 20);
            body.set(geminiJson("Just some unstructured rambling with no fields"));

            AdvisorProposal fuelFallback = advisor.advise("CAR-01", fuelTight, "NONE");
            assertTrue(fuelFallback.enabled());
            assertEquals("FALLBACK", fuelFallback.source());
            assertEquals("LIFT_AND_COAST", fuelFallback.recommendedAction());

            // 5. HTTP 429 -> falls back cleanly on puncture event
            status.set(429);
            body.set("{}");
            Map<String, Object> puncture = baselineTelemetry();
            puncture.put("tire.pressure_psi", 15.2);
            AdvisorProposal punctureFallback = advisor.advise("CAR-01", puncture, "PUNCTURE");
            assertTrue(punctureFallback.enabled());
            assertEquals("FALLBACK", punctureFallback.source());
            assertEquals("EMERGENCY_PIT", punctureFallback.recommendedAction());

            // 6. Toggle OFF live -> returns DISABLED immediately and clears cache
            advisor.setEnabled(false);
            assertFalse(advisor.isEnabled());
            int hitsBeforeDisable = hits.get();
            AdvisorProposal bypassedAgain = advisor.advise("CAR-01", telemetry, "RAIN_HEAVY");
            assertFalse(bypassedAgain.enabled());
            assertEquals("DISABLED", bypassedAgain.source());
            assertEquals(hitsBeforeDisable, hits.get());

            // Non-mutation & precondition checks
            assertEquals(before, telemetry, "advise(...) must not mutate caller telemetry map");
            assertThrows(NullPointerException.class, () -> advisor.advise(null, telemetry, "NONE"));
            assertThrows(IllegalArgumentException.class, () -> advisor.advise("  ", telemetry, "NONE"));
            assertThrows(NullPointerException.class, () -> advisor.advise("CAR-01", null, "NONE"));
            assertThrows(NullPointerException.class, () -> advisor.advise("CAR-01", telemetry, null));
        } finally {
            server.stop(0);
        }
    }

    /**
     * Equivalence Partitions: verifies offline deterministic {@link GeminiStrategyAdvisor} fallback
     * covers wet crossover, high-wear undercut, low-ERS harvest, and balanced stay-out states.
     */
    @Test
    void offlineStrategyAdvisorFallbackCoversAllTacticalRaceConditions() {
        GeminiStrategyAdvisor offlineAdvisor = new GeminiStrategyAdvisor(
                new GeminiGateway(GeminiConfig.offlineFallbackOnly()), true);

        Map<String, Object> wet = baselineTelemetry();
        wet.put("track.wetness", 45.0);
        assertEquals("BOX_INTERMEDIATES", offlineAdvisor.advise("CAR-01", wet, "RAIN_HEAVY").recommendedAction());

        Map<String, Object> highWear = baselineTelemetry();
        highWear.put("tire.wear", 74.0);
        assertEquals("PROPOSE_UNDERCUT", offlineAdvisor.advise("CAR-02", highWear, "NONE").recommendedAction());

        Map<String, Object> lowErs = baselineTelemetry();
        lowErs.put("ers.battery_pct", 18.0);
        assertEquals("HARVEST_ERS", offlineAdvisor.advise("CAR-03", lowErs, "NONE").recommendedAction());

        Map<String, Object> balanced = baselineTelemetry();
        AdvisorProposal stayOut = offlineAdvisor.advise("CAR-04", balanced, "NONE");
        assertEquals("STAY_OUT", stayOut.recommendedAction());
        assertEquals("FALLBACK", stayOut.source());
        assertEquals(0L, offlineAdvisor.getRemoteCallCount());
    }

    private static HttpServer startStubServer(
            AtomicInteger statusCodeToServe,
            AtomicReference<String> bodyToServe,
            AtomicInteger hitCounter,
            AtomicReference<String> observedApiKeyHeader
    ) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            hitCounter.incrementAndGet();
            observedApiKeyHeader.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            exchange.getRequestBody().readAllBytes();
            byte[] responseBytes = bodyToServe.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCodeToServe.get(), responseBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(responseBytes);
            }
        });
        server.start();
        return server;
    }

    private static String geminiJson(String candidateText) {
        String escaped = candidateText
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n");
        return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + escaped + "\"}]}}]}";
    }

    private static Map<String, Object> baselineTelemetry() {
        Map<String, Object> map = new HashMap<>();
        map.put("track.pit_open", true);
        map.put("track.flag", "GREEN");
        map.put("track.wetness", 0.0);
        map.put("track.low_grip", false);
        map.put("fuel.kg", 42.0);
        map.put("fuel.burn_per_lap", 1.6);
        map.put("fuel.saving_active", false);
        map.put("race.laps_left", 20);
        map.put("race.is_wet_race", false);
        map.put("race.gap_ahead", 3.5);
        map.put("race.gap_behind", 3.5);
        map.put("race.rejoin_traffic", false);
        map.put("race.rival_just_pitted", false);
        map.put("race.rival_in_traffic", false);
        map.put("tire.wear", 35.0);
        map.put("tire.pressure_psi", 22.0);
        map.put("tire.stint_cap", 0);
        map.put("tire.laps_on_set", 10);
        map.put("tire.dry_compounds_used", 2);
        map.put("tire.compound", "MEDIUM");
        map.put("tire.carcass_temp", 94.0);
        map.put("ers.battery_pct", 65.0);
        map.put("radio.tag", "NONE");
        map.put("telemetry.sector_loss_sec", 0.1);
        map.put("telemetry.dry_line_formed", true);
        map.put("telemetry.lap_delta", 0.1);
        return map;
    }
}
