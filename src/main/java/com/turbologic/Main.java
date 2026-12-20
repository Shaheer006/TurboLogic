package com.turbologic;

import com.turbologic.ai.GeminiConfig;
import com.turbologic.ai.GeminiGateway;
import com.turbologic.ai.GeminiRadioInterpreter;
import com.turbologic.ai.GeminiStrategyAdvisor;
import com.turbologic.api.PitWallServer;
import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.shared.RadioInterpreter;
import com.turbologic.shared.RuleEngine;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.sim.StubRuleEngine;
import com.turbologic.strategy.RecursivePitPlanner;

/**
 * Main entry point for TurboLogic — Autonomous 2026 FIA Formula 1 Race Strategy,
 * Telemetry Invariants, and Rule Execution Engine.
 *
 * <p>Wires together:
 * <ul>
 *   <li>{@link StubRuleEngine} (swapped for Track A's ANTLR4 {@code TurboDSLEngine} at integration)</li>
 *   <li>{@link RaceControlStore} (thread-safe multi-car Phase 2 ADT)</li>
 *   <li>{@link RecursivePitPlanner} (recursive multi-lap strategy solver)</li>
 *   <li>{@link SilverstoneTelemetrySimulator} &amp; adaptive {@link CarAgentPool} ({@code TURBOLOGIC_CARS}, default 4)</li>
 *   <li>{@link GeminiRadioInterpreter} &amp; toggleable {@link GeminiStrategyAdvisor} ({@code GEMINI_MODEL}, default {@code gemini-3.5-flash-lite})</li>
 *   <li>{@link PitWallServer} serving the 2-tab Pit-Wall UI on {@code TURBOLOGIC_PORT} (default 7070)</li>
 * </ul>
 */
public final class Main {

    private Main() {
        // Entry point class
    }

    /**
     * Boots the full TurboLogic Silverstone autonomous pit-wall system and registers a clean
     * JVM shutdown hook for graceful thread-pool and server termination.
     *
     * <p><b>Preconditions:</b> None; reads optional {@code TURBOLOGIC_PORT}, {@code TURBOLOGIC_CARS},
     * {@code GEMINI_API_KEY}, and {@code GEMINI_MODEL} environment variables with safe defaults.
     * <p><b>Postconditions:</b> Concurrent car workers and the Javalin Pit-Wall server are running
     * until the JVM receives a shutdown signal.
     *
     * @param args unused CLI arguments
     */
    public static void main(String[] args) {
        int port = PitWallServer.resolveConfiguredPort();
        int initialCars = CarAgentPool.resolveConfiguredCarCount();
        GeminiConfig geminiConfig = GeminiConfig.fromEnvironment();

        RuleEngine ruleEngine = new StubRuleEngine();
        RaceControlStore raceStore = new RaceControlStore();
        RecursivePitPlanner pitPlanner = new RecursivePitPlanner();
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(initialCars);

        GeminiGateway geminiGateway = new GeminiGateway(geminiConfig);
        RadioInterpreter radioInterpreter = new GeminiRadioInterpreter(geminiGateway);
        GeminiStrategyAdvisor strategyAdvisor = new GeminiStrategyAdvisor(geminiGateway, false);

        CarAgentPool carPool = new CarAgentPool(
                simulator,
                ruleEngine,
                pitPlanner,
                raceStore,
                strategyAdvisor,
                initialCars,
                CarAgentPool.DEFAULT_TICK_INTERVAL_MS
        );

        PitWallServer server = new PitWallServer(
                raceStore,
                simulator,
                carPool,
                ruleEngine,
                radioInterpreter,
                strategyAdvisor
        );

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            carPool.stop();
        }, "turbologic-shutdown"));

        carPool.start();
        int boundPort = server.start(port);

        System.out.println("===================================================================");
        System.out.println(" TurboLogic Pit-Wall Server running at http://localhost:" + boundPort + "/");
        System.out.println(" Active Cars: " + initialCars + " | Rules Loaded: " + ruleEngine.getLoadedRuleCount());
        System.out.println(" Gemini Model: " + geminiConfig.model()
                + " | Mode: " + (geminiConfig.hasApiKey() ? "LIVE API + FALLBACK" : "LOCAL DETERMINISTIC FALLBACK"));
        System.out.println("===================================================================");
    }
}
