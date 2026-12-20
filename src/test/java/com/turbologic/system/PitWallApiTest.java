package com.turbologic.system;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.turbologic.ai.GeminiConfig;
import com.turbologic.ai.GeminiGateway;
import com.turbologic.ai.GeminiRadioInterpreter;
import com.turbologic.ai.GeminiStrategyAdvisor;
import com.turbologic.api.PitWallServer;
import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.sim.StubRuleEngine;
import com.turbologic.strategy.RecursivePitPlanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests verifying {@link PitWallServer}'s Javalin 7.2.3 static UI hosting,
 * live WebSocket telemetry stream ({@code /ws/telemetry}), and all 5 REST endpoints from
 * TurboLogic Section 7.1.
 *
 * <p><b>Testing Strategy (SE314 Verification Matrix):</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>Static UI hosting ({@code GET /}, {@code GET /styles.css}, {@code GET /js/app.js}).</li>
 *       <li>Live telemetry streaming ({@code GET /api/state} and {@code WS /ws/telemetry}).</li>
 *       <li>Driver radio pipeline ({@code POST /api/radio} extracting canonical tags via offline fallback).</li>
 *       <li>Live middle-advisor toggling ({@code POST /api/advisor/toggle} {@code true} / {@code false}).</li>
 *       <li>Interactive scenarios ({@code TOGGLE_RAIN}, {@code SAFETY_CAR}, {@code CLOSE_PIT},
 *           {@code FUEL_CRITICAL}, {@code PUNCTURE}, {@code PLAY_PAUSE}, {@code SET_CARS}).</li>
 *       <li>Rule inspection &amp; live hot-reload ({@code GET /api/rules}, valid vs. invalid
 *           {@code POST /api/rules/reload} preserving previous valid ruleset).</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values &amp; Error Cases:</b> ephemeral port {@code 0}, {@code SET_CARS} at
 *       valid {@code 2, 6} vs. invalid {@code 1, 9}, unknown scenario action, unknown {@code carId},
 *       and missing required request fields returning HTTP 400.</li>
 * </ul>
 */
class PitWallApiTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private RaceControlStore raceStore;
    private SilverstoneTelemetrySimulator simulator;
    private StubRuleEngine ruleEngine;
    private GeminiStrategyAdvisor strategyAdvisor;
    private CarAgentPool carPool;
    private PitWallServer server;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        ruleEngine = new StubRuleEngine();
        raceStore = new RaceControlStore();
        RecursivePitPlanner pitPlanner = new RecursivePitPlanner();
        simulator = new SilverstoneTelemetrySimulator(4);

        GeminiGateway offlineGateway = new GeminiGateway(GeminiConfig.offlineFallbackOnly());
        GeminiRadioInterpreter radioInterpreter = new GeminiRadioInterpreter(offlineGateway);
        strategyAdvisor = new GeminiStrategyAdvisor(offlineGateway, false);

        carPool = new CarAgentPool(simulator, ruleEngine, pitPlanner, raceStore, strategyAdvisor, 4, 25L);
        server = new PitWallServer(raceStore, simulator, carPool, ruleEngine, radioInterpreter, strategyAdvisor);

        carPool.start();
        port = server.start(0);

        // Wait briefly for initial 4-car snapshots to land in RaceControlStore
        long deadline = System.currentTimeMillis() + 2000L;
        while (raceStore.getActiveCarCount() < 4 && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L);
        }
        assertEquals(4, raceStore.getActiveCarCount());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
        if (carPool != null) {
            carPool.stop();
        }
    }

    /**
     * Equivalence Partition: verifies static zero-build Pit-Wall UI files are served from
     * {@code /public} and {@code GET /api/state} returns a valid live JSON grid frame.
     */
    @Test
    void servesStaticPitWallUiAndLiveStateSnapshot() throws Exception {
        HttpResponse<String> htmlRes = get("/");
        assertEquals(200, htmlRes.statusCode());
        assertTrue(htmlRes.body().contains("TURBOLOGIC"));
        assertTrue(htmlRes.body().contains("/js/app.js"));
        assertTrue(htmlRes.body().contains("/js/telemetryStudio.js"));

        HttpResponse<String> cssRes = get("/styles.css");
        assertEquals(200, cssRes.statusCode());
        assertTrue(cssRes.body().contains("pitwall-shell"));

        HttpResponse<String> stateRes = get("/api/state");
        assertEquals(200, stateRes.statusCode());
        JsonNode frame = mapper.readTree(stateRes.body());
        assertEquals("Silverstone", frame.path("trackStatus").path("circuit").asText());
        assertEquals(4, frame.path("cars").size());
        assertFalse(frame.path("middleAdvisorEnabled").asBoolean());
        assertEquals(26, frame.path("cars").get(0).path("telemetry").size());
    }

    /**
     * Equivalence Partition: verifies live WebSocket stream {@code WS /ws/telemetry} pushes
     * well-formed JSON race frames on connection.
     */
    @Test
    void webSocketStreamPushesLiveTelemetryFrameOnConnect() throws Exception {
        CompletableFuture<String> firstMessage = new CompletableFuture<>();
        StringBuilder buffer = new StringBuilder();

        WebSocket ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws/telemetry"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            firstMessage.complete(buffer.toString());
                        }
                        webSocket.request(1);
                        return null;
                    }
                })
                .get(5, TimeUnit.SECONDS);

        try {
            String rawFrame = firstMessage.get(5, TimeUnit.SECONDS);
            JsonNode frame = mapper.readTree(rawFrame);
            assertEquals("Silverstone", frame.path("trackStatus").path("circuit").asText());
            assertTrue(frame.path("cars").isArray());
            assertTrue(frame.path("activeWorkerThreads").isArray());
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
        }
    }

    /**
     * Equivalence Partition: verifies {@code POST /api/radio} and {@code POST /api/advisor/toggle}
     * update backend AI and store state live.
     */
    @Test
    void radioEndpointAndAdvisorToggleUpdateLiveState() throws Exception {
        HttpResponse<String> radioRes = post("/api/radio",
                "{\"carId\":\"CAR-01\",\"rawText\":\"Rear left puncture, massive air loss!\"}");
        assertEquals(200, radioRes.statusCode());
        JsonNode radioJson = mapper.readTree(radioRes.body());
        assertEquals("PUNCTURE", radioJson.path("extractedTag").asText());
        assertEquals("FALLBACK", radioJson.path("source").asText());

        // Toggle middle StrategyAdvisor ON then OFF
        HttpResponse<String> enableRes = post("/api/advisor/toggle", "{\"enabled\":true}");
        assertEquals(200, enableRes.statusCode());
        assertTrue(mapper.readTree(enableRes.body()).path("middleAdvisorEnabled").asBoolean());
        assertTrue(strategyAdvisor.isEnabled());
        assertTrue(raceStore.isMiddleAdvisorEnabled());

        HttpResponse<String> disableRes = post("/api/advisor/toggle", "{\"enabled\":false}");
        assertEquals(200, disableRes.statusCode());
        assertFalse(mapper.readTree(disableRes.body()).path("middleAdvisorEnabled").asBoolean());
        assertFalse(strategyAdvisor.isEnabled());
        assertFalse(raceStore.isMiddleAdvisorEnabled());

        // Invalid carId returns HTTP 400
        HttpResponse<String> badCar = post("/api/radio", "{\"carId\":\"CAR-99\",\"rawText\":\"hello\"}");
        assertEquals(400, badCar.statusCode());
    }

    /**
     * Equivalence Partitions &amp; Boundary Values: verifies all 7 {@code POST /api/scenario}
     * commands plus HTTP 400 rejection on out-of-range {@code SET_CARS} and unknown actions.
     */
    @Test
    void scenarioEndpointHandlesAllRaceControlsAndRejectsInvalidBoundaries() throws Exception {
        HttpResponse<String> rain = post("/api/scenario", "{\"action\":\"TOGGLE_RAIN\"}");
        assertEquals(200, rain.statusCode());
        assertTrue(mapper.readTree(rain.body()).path("trackStatus").path("wetness").asDouble() >= 30.0);

        HttpResponse<String> sc = post("/api/scenario", "{\"action\":\"SAFETY_CAR\"}");
        assertEquals(200, sc.statusCode());
        assertEquals("SC", mapper.readTree(sc.body()).path("trackStatus").path("flag").asText());

        HttpResponse<String> closePit = post("/api/scenario", "{\"action\":\"CLOSE_PIT\"}");
        assertEquals(200, closePit.statusCode());
        assertFalse(mapper.readTree(closePit.body()).path("trackStatus").path("pitOpen").asBoolean());

        HttpResponse<String> fuel = post("/api/scenario", "{\"action\":\"FUEL_CRITICAL\",\"carId\":\"CAR-01\"}");
        assertEquals(200, fuel.statusCode());

        HttpResponse<String> puncture = post("/api/scenario", "{\"action\":\"PUNCTURE\",\"carId\":\"CAR-02\"}");
        assertEquals(200, puncture.statusCode());

        HttpResponse<String> pause = post("/api/scenario", "{\"action\":\"PLAY_PAUSE\"}");
        assertEquals(200, pause.statusCode());
        assertTrue(mapper.readTree(pause.body()).path("paused").asBoolean());

        // Valid SET_CARS scaling boundaries
        HttpResponse<String> scaleUp = post("/api/scenario", "{\"action\":\"SET_CARS\",\"value\":6}");
        assertEquals(200, scaleUp.statusCode());
        assertEquals(6, carPool.getActiveCarCount());

        HttpResponse<String> scaleMin = post("/api/scenario", "{\"action\":\"SET_CARS\",\"value\":2}");
        assertEquals(200, scaleMin.statusCode());
        assertEquals(2, carPool.getActiveCarCount());

        // Invalid SET_CARS boundaries and unknown action -> HTTP 400
        assertEquals(400, post("/api/scenario", "{\"action\":\"SET_CARS\",\"value\":1}").statusCode());
        assertEquals(400, post("/api/scenario", "{\"action\":\"SET_CARS\",\"value\":9}").statusCode());
        assertEquals(400, post("/api/scenario", "{\"action\":\"UNKNOWN_CMD\"}").statusCode());
    }

    /**
     * Equivalence Partitions &amp; Boundary Values: verifies playback speed multiplier
     * ({@code SET_SPEED}), explicit track flags ({@code SET_FLAG}), composable car injectors,
     * and curated 1-click demo presets ({@code APPLY_SCENARIO}).
     */
    @Test
    void speedMultiplierCarInjectorsAndDemoPresetsWorkAndRejectInvalidInputs() throws Exception {
        HttpResponse<String> speed2x = post("/api/scenario", "{\"action\":\"SET_SPEED\",\"value\":2.0}");
        assertEquals(200, speed2x.statusCode());
        assertEquals(2.0, mapper.readTree(speed2x.body()).path("speedMultiplier").asDouble(), 1e-6);
        assertEquals(400, post("/api/scenario", "{\"action\":\"SET_SPEED\",\"value\":10.0}").statusCode());

        HttpResponse<String> vscFlag = post("/api/scenario", "{\"action\":\"SET_FLAG\",\"value\":\"VSC\"}");
        assertEquals(200, vscFlag.statusCode());
        assertEquals("VSC", mapper.readTree(vscFlag.body()).path("trackStatus").path("flag").asText());

        // Composable car injectors
        assertEquals(200, post("/api/scenario", "{\"action\":\"HIGH_WEAR\",\"carId\":\"CAR-01\"}").statusCode());
        assertEquals(200, post("/api/scenario", "{\"action\":\"STINT_CAP\",\"carId\":\"CAR-01\"}").statusCode());
        assertEquals(200, post("/api/scenario", "{\"action\":\"RIVAL_OVERCUT\",\"carId\":\"CAR-01\"}").statusCode());
        assertEquals(200, post("/api/scenario", "{\"action\":\"LOW_ERS\",\"carId\":\"CAR-01\"}").statusCode());
        assertEquals(200, post("/api/scenario", "{\"action\":\"RESTORE_CAR\",\"carId\":\"CAR-01\"}").statusCode());

        // Curated Demo Presets
        HttpResponse<String> s04 = post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S04_PIT_CLOSED_RED_FLAG\"}");
        assertEquals(200, s04.statusCode());
        JsonNode s04Json = mapper.readTree(s04.body());
        assertEquals("RED", s04Json.path("trackStatus").path("flag").asText());
        assertFalse(s04Json.path("trackStatus").path("pitOpen").asBoolean());

        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S03_FUEL_VETO_OVERCUT\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S06_PUNCTURE_FUSION\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S08_TWO_COMPOUND\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S09_HEAVY_RAIN\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S10_SC_CHEAP_STOP\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S11_OVERTAKE_ATTACK\"}").statusCode());
        assertEquals(200, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S12_GRAINING_STAY_OUT\"}").statusCode());

        HttpResponse<String> reset = post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"RESET_CLEAN\"}");
        assertEquals(200, reset.statusCode());
        JsonNode resetJson = mapper.readTree(reset.body());
        assertEquals("GREEN", resetJson.path("trackStatus").path("flag").asText());
        assertTrue(resetJson.path("trackStatus").path("pitOpen").asBoolean());
        assertEquals(1.0, resetJson.path("speedMultiplier").asDouble(), 1e-6);

        assertEquals(400, post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"NO_SUCH_PRESET\"}").statusCode());
    }

    /**
     * Equivalence Partitions: verifies {@code GET /api/rules} and {@code POST /api/rules/reload}
     * hot-swap on valid TurboDSL and structured line/column error rejection on invalid syntax
     * without interrupting the live race.
     */
    @Test
    void rulesEndpointsSupportInspectionHotReloadAndSyntaxErrorProtection() throws Exception {
        HttpResponse<String> getRules = get("/api/rules");
        assertEquals(200, getRules.statusCode());
        JsonNode initial = mapper.readTree(getRules.body());
        assertEquals(15, initial.path("loadedRuleCount").asInt());
        assertFalse(initial.path("sourceText").asText().isBlank());

        // Invalid DSL -> success == false with structured diagnostics; prior 15 rules preserved
        HttpResponse<String> badReload = post("/api/rules/reload",
                "{\"sourceText\":\"RULE BrokenHeaderWithoutQuotes\\nWHEN true\\nTHEN VETO(\\\"PIT_CALL\\\")\"}");
        assertEquals(200, badReload.statusCode());
        JsonNode badJson = mapper.readTree(badReload.body());
        assertFalse(badJson.path("success").asBoolean());
        assertEquals(15, badJson.path("loadedRuleCount").asInt());
        assertTrue(badJson.path("errors").size() >= 1);
        assertEquals(1, badJson.path("errors").get(0).path("line").asInt());

        // Valid DSL -> success == true and updates rule count live
        String validPayload = mapper.writeValueAsString(
                java.util.Map.of("sourceText",
                        "RULE \"PitClosed\" TYPE SAFETY PRIORITY 100:\n"
                                + "WHEN track.pit_open == false\n"
                                + "THEN VETO(\"PIT_CALL\")\n"));
        HttpResponse<String> goodReload = post("/api/rules/reload", validPayload);
        assertEquals(200, goodReload.statusCode());
        JsonNode goodJson = mapper.readTree(goodReload.body());
        assertTrue(goodJson.path("success").asBoolean());
        assertEquals(1, goodJson.path("loadedRuleCount").asInt());
        assertEquals(0, goodJson.path("errors").size());
        assertEquals(1, ruleEngine.getLoadedRuleCount());
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> post(String path, String jsonBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
