package com.turbologic.system;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.turbologic.Main;
import com.turbologic.ai.GeminiConfig;
import com.turbologic.ai.GeminiGateway;
import com.turbologic.ai.GeminiRadioInterpreter;
import com.turbologic.ai.GeminiStrategyAdvisor;
import com.turbologic.api.PitWallServer;
import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioInterpreter;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.strategy.RecursivePitPlanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full-stack end-to-end integration test verifying seamless interoperability between
 * Track A's ANTLR4 {@link TurboDSLEngine} ({@code com.turbologic.engine/dsl/model}) and
 * Track B's Silverstone simulator, {@link RaceControlStore}, {@link RecursivePitPlanner},
 * {@link CarAgentPool}, {@link GeminiRadioInterpreter}, {@link GeminiStrategyAdvisor},
 * and Javalin {@link PitWallServer}.
 *
 * <p><b>Testing Strategy (SE314 Integration Matrix):</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>Production rule loading via {@link Main#loadProductionRuleEngine(java.nio.file.Path)}
 *           from {@code rules/f1_strategy.turbo} (15 FIA 2026 rules) streaming live 26-field frames.</li>
 *       <li>Real ANTLR4 {@code SAFETY}-before-{@code STRATEGY} veto enforcement ({@code S03_FUEL_VETO_OVERCUT}
 *           blocking {@code PUSH_MODE} while preserving {@code HOLD_POSITION}, and
 *           {@code S04_PIT_CLOSED_RED_FLAG} blocking {@code PROPOSE_PIT}).</li>
 *       <li>Full 4-stage Agentic Loop: {@code POST /api/radio} ({@code RadioInterpreter}) +
 *           live toggled {@code StrategyAdvisor} + {@code TurboDSLEngine} puncture fusion triggering
 *           an autonomous pit stop.</li>
 *       <li>Live ANTLR4 hot-reload ({@code POST /api/rules/reload}): syntax-error recovery preserving
 *           all 15 active rules, followed by compiling and executing a brand-new custom {@code .turbo}
 *           rule live on running car worker threads.</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values:</b> ephemeral port {@code 0}, live 4-car concurrent pool at {@code 20 ms}
 *       worker cadence, and JVM {@code -ea} assertions validating both Track A's
 *       {@code RaceStateContext.checkRep()} and Track B's {@code RaceControlStore.checkRep()}.</li>
 * </ul>
 */
class EndToEndIntegrationTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private TurboDSLEngine ruleEngine;
    private RaceControlStore raceStore;
    private SilverstoneTelemetrySimulator simulator;
    private GeminiStrategyAdvisor strategyAdvisor;
    private CarAgentPool carPool;
    private PitWallServer server;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        ruleEngine = Main.loadProductionRuleEngine(Main.DEFAULT_RULES_PATH);
        raceStore = new RaceControlStore();
        RecursivePitPlanner pitPlanner = new RecursivePitPlanner();
        simulator = new SilverstoneTelemetrySimulator(4);

        GeminiGateway offlineGateway = new GeminiGateway(GeminiConfig.offlineFallbackOnly());
        RadioInterpreter radioInterpreter = new GeminiRadioInterpreter(offlineGateway);
        strategyAdvisor = new GeminiStrategyAdvisor(offlineGateway, false);

        carPool = new CarAgentPool(simulator, ruleEngine, pitPlanner, raceStore, strategyAdvisor, 4, 20L);
        server = new PitWallServer(raceStore, simulator, carPool, ruleEngine, radioInterpreter, strategyAdvisor);

        carPool.start();
        port = server.start(0);

        waitUntil(() -> raceStore.getActiveCarCount() == 4, 3000L);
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
     * Equivalence Partition: verifies Track A's real {@link TurboDSLEngine} enforces
     * {@code SAFETY}-before-{@code STRATEGY} vetoes live across both {@code S03_FUEL_VETO_OVERCUT}
     * and {@code S04_PIT_CLOSED_RED_FLAG} triggered via Javalin {@code POST /api/scenario}.
     */
    @Test
    void realTurboDslEngineEnforcesLiveSafetyVetoesEndToEnd() throws Exception {
        // Confirm real 15-rule ANTLR4 ruleset loaded cleanly from rules/f1_strategy.turbo
        HttpResponse<String> rulesRes = get("/api/rules");
        assertEquals(200, rulesRes.statusCode());
        JsonNode rulesJson = mapper.readTree(rulesRes.body());
        assertEquals(15, rulesJson.path("loadedRuleCount").asInt());
        assertTrue(rulesJson.path("sourceText").asText().contains("FuelSampleReserveInvariant"));

        // Trigger S03: Fuel critical + rival in traffic on CAR-01
        HttpResponse<String> s03Res = post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-01\",\"value\":\"S03_FUEL_VETO_OVERCUT\"}");
        assertEquals(200, s03Res.statusCode());

        waitUntil(() -> raceStore.getCarState("CAR-01")
                .map(CarStateSnapshot::latestReport)
                .map(r -> r.activeVetoes().contains("PUSH_MODE")
                        && r.vetoedActions().stream().anyMatch(v -> "SET_MODE".equals(v.actionType())))
                .orElse(false), 3000L);

        EvaluationReport s03Report = raceStore.getCarState("CAR-01").orElseThrow().latestReport();
        assertTrue(s03Report.triggeredSafetyRules().contains("FuelSampleReserveInvariant"));
        assertTrue(s03Report.triggeredStrategyRules().contains("RivalTrafficOvercutExtension"));
        assertTrue(s03Report.activeVetoes().contains("PUSH_MODE"));
        assertTrue(s03Report.executedActions().stream()
                .anyMatch(a -> "HOLD_POSITION".equals(a.actionType())
                        && "RivalTrafficOvercutExtension".equals(a.ruleName())));
        assertTrue(s03Report.radioMessages().stream()
                .noneMatch(m -> "RivalTrafficOvercutExtension".equals(m.ruleName())),
                "Real TurboDSLEngine must silence conflicting strategy radio when vetoed");

        // Trigger S04: Red Flag + Closed Pit Lane on CAR-02 -> PIT_CALL veto blocks RedFlagFreeCompoundChange
        HttpResponse<String> s04Res = post("/api/scenario",
                "{\"action\":\"APPLY_SCENARIO\",\"carId\":\"CAR-02\",\"value\":\"S04_PIT_CLOSED_RED_FLAG\"}");
        assertEquals(200, s04Res.statusCode());

        waitUntil(() -> raceStore.getCarState("CAR-02")
                .map(CarStateSnapshot::latestReport)
                .map(r -> r.activeVetoes().contains("PIT_CALL")
                        && r.vetoedActions().stream()
                                .anyMatch(v -> "PROPOSE_PIT".equals(v.actionType())
                                        && "PIT_CALL".equals(v.blockedByVeto())))
                .orElse(false), 3000L);

        EvaluationReport s04Report = raceStore.getCarState("CAR-02").orElseThrow().latestReport();
        assertTrue(s04Report.triggeredSafetyRules().contains("PitLaneClosedVeto"));
        assertTrue(s04Report.triggeredStrategyRules().contains("RedFlagFreeCompoundChange"));
        assertFalse(raceStore.getCarState("CAR-02").orElseThrow().inPit(),
                "Vetoed pit call must never place CAR-02 into the pit lane");
    }

    /**
     * Equivalence Partition: verifies full 4-stage hybrid agentic loop across
     * {@code POST /api/advisor/toggle}, {@code POST /api/radio} ({@link GeminiRadioInterpreter}),
     * {@link GeminiStrategyAdvisor}, {@link TurboDSLEngine}, and {@link SilverstoneTelemetrySimulator}.
     */
    @Test
    void fullAgenticPipelineFusesRadioAndTelemetryToExecuteAutonomousPitStop() throws Exception {
        // Plug in middle StrategyAdvisor live
        HttpResponse<String> toggleRes = post("/api/advisor/toggle", "{\"enabled\":true}");
        assertEquals(200, toggleRes.statusCode());
        assertTrue(mapper.readTree(toggleRes.body()).path("middleAdvisorEnabled").asBoolean());

        // Inject puncture pressure + send messy radio transcript through POST /api/radio
        HttpResponse<String> punctureRes = post("/api/scenario",
                "{\"action\":\"PUNCTURE\",\"carId\":\"CAR-03\"}");
        assertEquals(200, punctureRes.statusCode());

        HttpResponse<String> radioRes = post("/api/radio",
                "{\"carId\":\"CAR-03\",\"rawText\":\"Rear left tyre blowout, losing air fast!\"}");
        assertEquals(200, radioRes.statusCode());
        JsonNode radioJson = mapper.readTree(radioRes.body());
        assertEquals("PUNCTURE", radioJson.path("extractedTag").asText());

        // Wait for real TurboDSLEngine to evaluate puncture fusion and physically send CAR-03 into pit lane
        waitUntil(() -> raceStore.getCarState("CAR-03")
                .map(s -> s.inPit() && s.latestAdvisor().enabled())
                .orElse(false), 3000L);

        CarStateSnapshot car3 = raceStore.getCarState("CAR-03").orElseThrow();
        assertTrue(car3.inPit(), "Approved CriticalPunctureFusionAbort must send CAR-03 into pit lane");
        assertTrue(car3.latestAdvisor().enabled(), "Middle StrategyAdvisor proposal must be active");
        assertEquals(26, car3.telemetry().size(), "Canonical 26-field telemetry contract preserved");
        assertTrue(car3.recursivePlan().statesExplored() >= 1, "RecursivePitPlanner ran alongside TurboDSLEngine");
    }

    /**
     * Equivalence Partition &amp; Boundary Values: verifies live ANTLR4 hot-reload over
     * {@code POST /api/rules/reload} rejects malformed syntax gracefully without disrupting the
     * 15-rule race, then compiles and executes a brand-new custom {@code .turbo} rule live.
     */
    @Test
    void hotReloadRecoversGracefullyFromSyntaxErrorsAndExecutesNewAntlrCompiledRuleLive() throws Exception {
        // 1. Send broken TurboDSL syntax -> ANTLR4 returns line/column diagnostics and preserves 15 rules
        String brokenPayload = mapper.writeValueAsString(Map.of(
                "sourceText",
                "RULE \"BrokenRule\" TYPE SAFETY PRIORITY 100:\nWHEN tire.wear >= \nTHEN VETO(\"PIT_CALL\")\n"
        ));
        HttpResponse<String> badRes = post("/api/rules/reload", brokenPayload);
        assertEquals(200, badRes.statusCode());
        JsonNode badJson = mapper.readTree(badRes.body());
        assertFalse(badJson.path("success").asBoolean());
        assertEquals(15, badJson.path("loadedRuleCount").asInt());
        assertTrue(badJson.path("errors").size() >= 1);
        assertTrue(badJson.path("errors").get(0).path("line").asInt() >= 1);
        assertEquals(15, ruleEngine.getLoadedRuleCount());

        // Verify live grid is completely uninterrupted after failed reload
        HttpResponse<String> stateRes = get("/api/state");
        assertEquals(200, stateRes.statusCode());
        assertEquals(4, mapper.readTree(stateRes.body()).path("cars").size());

        // 2. Hot-reload a brand-new custom .turbo rule that StubRuleEngine could never execute
        String customDsl = """
                RULE "CustomLivePitWallAlert" TYPE STRATEGY PRIORITY 99:
                WHEN tire.wear >= 0
                THEN SET_MODE("CUSTOM_INTEGRATION_MODE") AND RADIO("Live ANTLR4 hot-reload rule active!")
                """;
        HttpResponse<String> goodRes = post("/api/rules/reload", mapper.writeValueAsString(Map.of("sourceText", customDsl)));
        assertEquals(200, goodRes.statusCode());
        JsonNode goodJson = mapper.readTree(goodRes.body());
        assertTrue(goodJson.path("success").asBoolean());
        assertEquals(1, goodJson.path("loadedRuleCount").asInt());
        assertEquals(0, goodJson.path("errors").size());

        // Prove running CarAgentWorker threads immediately evaluate the newly compiled ANTLR4 AST
        waitUntil(() -> raceStore.getCarState("CAR-01")
                .map(CarStateSnapshot::latestReport)
                .map(r -> r.triggeredStrategyRules().contains("CustomLivePitWallAlert")
                        && r.executedActions().stream().anyMatch(a ->
                                "SET_MODE".equals(a.actionType())
                                        && a.arguments().contains("CUSTOM_INTEGRATION_MODE")))
                .orElse(false), 3000L);

        EvaluationReport liveReport = raceStore.getCarState("CAR-01").orElseThrow().latestReport();
        assertTrue(liveReport.radioMessages().stream()
                .anyMatch(m -> "Live ANTLR4 hot-reload rule active!".equals(m.message())));
    }

    private static void waitUntil(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L);
        }
        assertTrue(condition.getAsBoolean(), "Condition not satisfied within " + timeoutMs + " ms");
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
