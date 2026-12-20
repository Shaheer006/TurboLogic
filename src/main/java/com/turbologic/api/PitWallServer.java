package com.turbologic.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.turbologic.ai.GeminiStrategyAdvisor;
import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.GridFrameSnapshot;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.concurrency.TrackStatusSnapshot;
import com.turbologic.shared.RadioInterpretation;
import com.turbologic.shared.RadioInterpreter;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.RuleEngine;
import com.turbologic.shared.StrategyAdvisor;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.sse.SseClient;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsContext;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Javalin 7.2.3 HTTP, WebSocket, and SSE Pit-Wall server serving the zero-build Silverstone UI
 * from {@code src/main/resources/public/} and exposing all interactive REST endpoints and live
 * race telemetry streams specified in TurboLogic Section 7.1.
 *
 * <p><b>Endpoints Exposed:</b>
 * <ul>
 *   <li>Static UI: {@code /} ({@code /public} on classpath)</li>
 *   <li>Live Streams: {@code WS /ws/telemetry}, {@code GET /api/stream} (SSE), {@code GET /api/state}</li>
 *   <li>Interactive REST: {@code POST /api/radio}, {@code POST /api/scenario},
 *       {@code POST /api/advisor/toggle}, {@code GET /api/rules}, {@code POST /api/rules/reload}</li>
 * </ul>
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * Active WebSocket sessions and SSE clients are tracked in thread-safe {@link ConcurrentHashMap}-backed
 * sets; server lifecycle transitions ({@link #start(int)}, {@link #stop()}) are serialized via
 * {@code lifecycleLock}; all backend collaborators ({@link RaceControlStore}, {@link SilverstoneTelemetrySimulator},
 * {@link CarAgentPool}, {@link RuleEngine}, {@link RadioInterpreter}, {@link StrategyAdvisor}) are
 * individually thread-safe.
 */
public final class PitWallServer implements AutoCloseable {

    /** Default HTTP port when {@code TURBOLOGIC_PORT} is unset. */
    public static final int DEFAULT_PORT = 7070;

    private static final long BROADCAST_INTERVAL_MS = 100L;

    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final RaceControlStore raceStore;
    private final SilverstoneTelemetrySimulator simulator;
    private final CarAgentPool carPool;
    private final RuleEngine ruleEngine;
    private final RadioInterpreter radioInterpreter;
    private final StrategyAdvisor strategyAdvisor;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final Set<WsContext> wsClients = ConcurrentHashMap.newKeySet();
    private final Set<SseClient> sseClients = ConcurrentHashMap.newKeySet();

    private Javalin app;
    private ScheduledExecutorService broadcaster;

    /**
     * Constructs a {@code PitWallServer} wired to TurboLogic's live backend components.
     *
     * <p><b>Preconditions:</b> All collaborator references are non-null.
     * <p><b>Postconditions:</b> The server is configured and ready to start on a caller-supplied port.
     *
     * @param raceStore        thread-safe multi-car race control store
     * @param simulator        live Silverstone telemetry simulator
     * @param carPool          adaptive N-car worker pool
     * @param ruleEngine       deterministic rule engine (stub or TurboDSL)
     * @param radioInterpreter start-hook radio interpreter (Gemini / fallback)
     * @param strategyAdvisor  toggleable middle-hook strategy advisor (Gemini / fallback)
     * @throws NullPointerException if any dependency is null
     */
    public PitWallServer(
            RaceControlStore raceStore,
            SilverstoneTelemetrySimulator simulator,
            CarAgentPool carPool,
            RuleEngine ruleEngine,
            RadioInterpreter radioInterpreter,
            StrategyAdvisor strategyAdvisor
    ) {
        this.raceStore = Objects.requireNonNull(raceStore, "raceStore must not be null");
        this.simulator = Objects.requireNonNull(simulator, "simulator must not be null");
        this.carPool = Objects.requireNonNull(carPool, "carPool must not be null");
        this.ruleEngine = Objects.requireNonNull(ruleEngine, "ruleEngine must not be null");
        this.radioInterpreter = Objects.requireNonNull(radioInterpreter, "radioInterpreter must not be null");
        this.strategyAdvisor = Objects.requireNonNull(strategyAdvisor, "strategyAdvisor must not be null");
    }

    /**
     * Resolves the configured HTTP port from {@code TURBOLOGIC_PORT}, defaulting to
     * {@value #DEFAULT_PORT} if unset, non-numeric, or outside {@code [1, 65535]}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is in {@code [1, 65535]}.
     *
     * @return validated TCP port number
     */
    public static int resolveConfiguredPort() {
        String envPort = System.getenv("TURBOLOGIC_PORT");
        if (envPort == null || envPort.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            int parsed = Integer.parseInt(envPort.trim());
            if (parsed >= 1 && parsed <= 65535) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // Fall back to default port
        }
        return DEFAULT_PORT;
    }

    /**
     * Starts the Javalin HTTP/WebSocket server on {@code port} (use {@code 0} for an OS-assigned
     * ephemeral port in tests) and starts the periodic live frame broadcaster.
     *
     * <p><b>Preconditions:</b> {@code 0 <= port <= 65535}.
     * <p><b>Postconditions:</b> Server is listening on {@link #getPort()} and ready to accept requests.
     *
     * @param port TCP port to bind ({@code 0} selects an available ephemeral port)
     * @return the actual bound port number ({@code > 0})
     * @throws IllegalArgumentException if {@code port} is outside {@code [0, 65535]}
     */
    public int start(int port) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be in [0, 65535], got: " + port);
        }
        lifecycleLock.lock();
        try {
            if (app != null) {
                return app.port();
            }

            app = Javalin.create(config -> {
                config.startup.showJavalinBanner = false;
                if (PitWallServer.class.getResource("/public") != null) {
                    config.staticFiles.add("/public", Location.CLASSPATH);
                }

                // Live telemetry streams and initial snapshot
                config.routes.get("/api/state", this::handleGetState);
                config.routes.ws("/ws/telemetry", ws -> {
                    ws.onConnect(ctx -> {
                        ctx.enableAutomaticPings();
                        wsClients.add(ctx);
                        sendFrameToWs(ctx, buildLiveFrameJson());
                    });
                    ws.onClose(wsClients::remove);
                    ws.onError(wsClients::remove);
                });
                config.routes.sse("/api/stream", sse -> {
                    sse.keepAlive();
                    sseClients.add(sse);
                    sse.onClose(() -> sseClients.remove(sse));
                    sendFrameToSse(sse, buildLiveFrameJson());
                });

                // Interactive REST endpoints (Section 7.1)
                config.routes.post("/api/radio", this::handlePostRadio);
                config.routes.post("/api/scenario", this::handlePostScenario);
                config.routes.post("/api/advisor/toggle", this::handleToggleAdvisor);
                config.routes.get("/api/rules", this::handleGetRules);
                config.routes.post("/api/rules/reload", this::handleReloadRules);

                // Consistent JSON error mapping
                config.routes.exception(IllegalArgumentException.class, (ex, ctx) ->
                        ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError(ex.getMessage())));
            });

            app.start(port);
            startBroadcaster();
            return app.port();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Returns the actual TCP port the server is bound to, or {@code -1} if stopped.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code > 0} when running, {@code -1} when stopped.
     *
     * @return bound port number or {@code -1}
     */
    public int getPort() {
        lifecycleLock.lock();
        try {
            return app == null ? -1 : app.port();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Stops the broadcaster scheduler, closes active stream clients, and shuts down Javalin cleanly.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getPort() == -1} and all streaming resources are released.
     */
    public void stop() {
        lifecycleLock.lock();
        try {
            if (broadcaster != null) {
                broadcaster.shutdownNow();
                broadcaster = null;
            }
            for (SseClient sse : sseClients) {
                try {
                    sse.close();
                } catch (RuntimeException ignored) {
                    // Best-effort close
                }
            }
            sseClients.clear();
            wsClients.clear();

            if (app != null) {
                app.stop();
                app = null;
            }
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Alias for {@link #stop()} supporting try-with-resources cleanup.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Server is stopped cleanly.
     */
    @Override
    public void close() {
        stop();
    }

    private void handleGetState(Context ctx) {
        ctx.json(captureLiveFrame());
    }

    private void handlePostRadio(Context ctx) {
        ApiDtos.RadioRequest req = ctx.bodyAsClass(ApiDtos.RadioRequest.class);
        if (req == null || req.rawText() == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("rawText is required"));
            return;
        }
        String carId = resolveTargetCarId(req.carId());
        if (carId == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("No active car available for radio"));
            return;
        }

        Map<String, Object> telemetry = raceStore.getCarState(carId)
                .map(CarStateSnapshot::telemetry)
                .orElseGet(Map::of);

        RadioInterpretation interpretation = radioInterpreter.interpret(req.rawText(), telemetry);
        simulator.injectRadioInterpretation(carId, interpretation);
        raceStore.recordEvent(
                carId,
                "RADIO",
                "Driver radio -> tag [" + interpretation.extractedTag() + "] (" + interpretation.source()
                        + ", " + interpretation.latencyMs() + "ms): \"" + req.rawText().trim() + "\""
        );

        broadcastNowAsync();
        ctx.json(interpretation);
    }

    private void handlePostScenario(Context ctx) {
        ApiDtos.ScenarioRequest req = ctx.bodyAsClass(ApiDtos.ScenarioRequest.class);
        if (req == null || req.action() == null || req.action().isBlank()) {
            ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("action is required"));
            return;
        }

        String action = req.action().trim().toUpperCase(Locale.ROOT);
        switch (action) {
            case "TOGGLE_RAIN" -> {
                TrackStatusSnapshot updated = simulator.toggleRain();
                raceStore.updateTrackStatus(updated);
                raceStore.recordEvent(
                        "RACE_CONTROL",
                        "SCENARIO",
                        updated.wetness() >= 30.0
                                ? "Rain shower started at Silverstone (wetness " + updated.wetness() + "%)"
                                : "Track drying at Silverstone (wetness 0%)"
                );
            }
            case "SAFETY_CAR" -> {
                TrackStatusSnapshot updated = simulator.toggleSafetyCar();
                raceStore.updateTrackStatus(updated);
                raceStore.recordEvent(
                        "RACE_CONTROL",
                        "SCENARIO",
                        "Track flag switched to " + updated.flag()
                );
            }
            case "CLOSE_PIT" -> {
                TrackStatusSnapshot updated = simulator.togglePitLaneClosed();
                raceStore.updateTrackStatus(updated);
                raceStore.recordEvent(
                        "RACE_CONTROL",
                        "SCENARIO",
                        updated.pitOpen() ? "Pit lane REOPENED by Race Control" : "Pit lane CLOSED by Race Control"
                );
            }
            case "FUEL_CRITICAL" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerFuelCritical(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected fuel-critical condition (< 1.2 kg FIA margin)");
            }
            case "PUNCTURE" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerPuncture(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected rear puncture (15.5 psi + PUNCTURE radio)");
            }
            case "PLAY_PAUSE" -> {
                boolean nextPaused;
                if (req.value() instanceof Boolean explicit) {
                    nextPaused = explicit;
                } else {
                    nextPaused = !simulator.isPaused();
                }
                simulator.setPaused(nextPaused);
                raceStore.recordEvent(
                        "RACE_CONTROL",
                        "SCENARIO",
                        nextPaused ? "Simulation PAUSED by Pit Wall" : "Simulation RESUMED by Pit Wall"
                );
            }
            case "SET_CARS" -> {
                int desiredCount = parseCarCountValue(req.value());
                carPool.scaleCarCount(desiredCount);
            }
            case "SET_FLAG" -> {
                String flag = req.value() == null ? "" : String.valueOf(req.value());
                TrackStatusSnapshot updated = simulator.setTrackFlag(flag);
                raceStore.updateTrackStatus(updated);
                raceStore.recordEvent("RACE_CONTROL", "SCENARIO", "Track flag set to " + updated.flag());
            }
            case "SET_SPEED" -> {
                double speed = parseDoubleValue(req.value(), "SET_SPEED");
                simulator.setSpeedMultiplier(speed);
                raceStore.recordEvent("RACE_CONTROL", "SCENARIO", "Simulation speed set to " + speed + "x");
            }
            case "HIGH_WEAR" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerHighWear(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected high tyre wear (72%) in clean-air undercut range");
            }
            case "STINT_CAP" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerStintCap(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected Qatar 27-lap mandatory stint cap (26/27)");
            }
            case "RIVAL_OVERCUT" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerRivalOvercut(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected rival pitted into traffic (Overcut window)");
            }
            case "LOW_ERS" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.triggerLowErs(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Injected low ERS battery (18%) for harvest mode");
            }
            case "RESTORE_CAR" -> {
                String carId = resolveTargetCarId(req.carId());
                simulator.restoreHealthyCar(carId);
                raceStore.recordEvent(carId, "SCENARIO", "Restored healthy baseline telemetry on " + carId);
            }
            case "APPLY_SCENARIO" -> {
                String scenarioId = req.value() == null ? "" : String.valueOf(req.value()).trim().toUpperCase(Locale.ROOT);
                String carId = resolveTargetCarId(req.carId());
                TrackStatusSnapshot updated = simulator.applyDemoScenario(scenarioId, carId);
                raceStore.updateTrackStatus(updated);
                if ("S06_PUNCTURE_FUSION".equals(scenarioId)) {
                    Map<String, Object> telemetry = raceStore.getCarState(carId)
                            .map(CarStateSnapshot::telemetry)
                            .orElseGet(Map::of);
                    RadioInterpretation interp = radioInterpreter.interpret(
                            "Rear left puncture, massive vibration and pressure drop!", telemetry);
                    simulator.injectRadioInterpretation(carId, interp);
                } else if ("S12_GRAINING_STAY_OUT".equals(scenarioId)) {
                    Map<String, Object> telemetry = raceStore.getCarState(carId)
                            .map(CarStateSnapshot::telemetry)
                            .orElseGet(Map::of);
                    RadioInterpretation interp = radioInterpreter.interpret(
                            "Front tyres are graining through Copse, should we box?", telemetry);
                    simulator.injectRadioInterpretation(carId, interp);
                }
                raceStore.recordEvent(carId, "SCENARIO", "Applied demo scenario [" + scenarioId + "]");
            }
            default -> {
                ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("Unsupported scenario action: " + action));
                return;
            }
        }

        ApiDtos.LiveFramePayload frame = captureLiveFrame();
        broadcastNowAsync();
        ctx.json(frame);
    }

    private void handleToggleAdvisor(Context ctx) {
        ApiDtos.AdvisorToggleRequest req = ctx.bodyAsClass(ApiDtos.AdvisorToggleRequest.class);
        if (req == null || req.enabled() == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("enabled boolean is required"));
            return;
        }
        boolean enabled = req.enabled();
        if (strategyAdvisor instanceof GeminiStrategyAdvisor geminiAdvisor) {
            geminiAdvisor.setEnabled(enabled);
        }
        raceStore.setMiddleAdvisorEnabled(enabled);
        raceStore.recordEvent(
                "RACE_CONTROL",
                "ADVISOR",
                enabled ? "Middle StrategyAdvisor hook PLUGGED IN" : "Middle StrategyAdvisor hook UNPLUGGED"
        );
        broadcastNowAsync();
        ctx.json(new ApiDtos.AdvisorToggleResponse(enabled));
    }

    private void handleGetRules(Context ctx) {
        ctx.json(new ApiDtos.RulesResponse(ruleEngine.getCurrentRulesSource(), ruleEngine.getLoadedRuleCount()));
    }

    private void handleReloadRules(Context ctx) {
        ApiDtos.RulesReloadRequest req = ctx.bodyAsClass(ApiDtos.RulesReloadRequest.class);
        if (req == null || req.sourceText() == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(new ApiDtos.ApiError("sourceText is required"));
            return;
        }
        ReloadResult result = ruleEngine.reloadRules(req.sourceText());
        raceStore.recordEvent(
                "RACE_CONTROL",
                "RULES",
                result.success()
                        ? "Hot-reloaded TurboDSL ruleset (" + result.loadedRuleCount() + " active rules)"
                        : "Rule reload rejected (" + result.errors().size() + " syntax diagnostic(s)); previous AST preserved"
        );
        broadcastNowAsync();
        ctx.json(result);
    }

    private String resolveTargetCarId(String requestedCarId) {
        List<String> active = carPool.getActiveCarIds();
        if (active.isEmpty()) {
            return null;
        }
        if (requestedCarId != null && !requestedCarId.isBlank()) {
            String trimmed = requestedCarId.trim();
            if (!active.contains(trimmed)) {
                throw new IllegalArgumentException("Car not active in current grid: " + trimmed);
            }
            return trimmed;
        }
        return active.get(0);
    }

    private static int parseCarCountValue(Object value) {
        if (value instanceof Number num) {
            double asDouble = num.doubleValue();
            if (Double.isFinite(asDouble) && Math.rint(asDouble) == asDouble) {
                return num.intValue();
            }
        } else if (value instanceof String str && !str.isBlank()) {
            try {
                return Integer.parseInt(str.trim());
            } catch (NumberFormatException ignored) {
                // Fall through to IllegalArgumentException
            }
        }
        throw new IllegalArgumentException("SET_CARS requires an integer value in [2, 8], got: " + value);
    }

    private static double parseDoubleValue(Object value, String actionName) {
        if (value instanceof Number num && Double.isFinite(num.doubleValue())) {
            return num.doubleValue();
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                double parsed = Double.parseDouble(str.trim());
                if (Double.isFinite(parsed)) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall through
            }
        }
        throw new IllegalArgumentException(actionName + " requires a numeric value, got: " + value);
    }

    private ApiDtos.LiveFramePayload captureLiveFrame() {
        GridFrameSnapshot frame = raceStore.captureGridFrame(carPool.getActiveWorkerThreads());
        return ApiDtos.LiveFramePayload.fromGridFrame(frame, simulator.isPaused(), simulator.getSpeedMultiplier());
    }

    private String buildLiveFrameJson() {
        try {
            return objectMapper.writeValueAsString(captureLiveFrame());
        } catch (Exception ex) {
            return "{\"error\":\"Serialization failed\"}";
        }
    }

    private void startBroadcaster() {
        broadcaster = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "turbologic-pitwall-broadcaster");
            t.setDaemon(true);
            return t;
        });
        broadcaster.scheduleAtFixedRate(
                this::broadcastFrame, BROADCAST_INTERVAL_MS, BROADCAST_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void broadcastNowAsync() {
        ScheduledExecutorService exec = this.broadcaster;
        if (exec != null && !exec.isShutdown()) {
            exec.execute(this::broadcastFrame);
        }
    }

    private void broadcastFrame() {
        if (wsClients.isEmpty() && sseClients.isEmpty()) {
            return;
        }
        String json = buildLiveFrameJson();
        for (WsContext ws : wsClients) {
            sendFrameToWs(ws, json);
        }
        for (SseClient sse : sseClients) {
            sendFrameToSse(sse, json);
        }
    }

    private void sendFrameToWs(WsContext ws, String json) {
        try {
            if (ws.session.isOpen()) {
                ws.send(json);
            } else {
                wsClients.remove(ws);
            }
        } catch (RuntimeException ex) {
            wsClients.remove(ws);
        }
    }

    private void sendFrameToSse(SseClient sse, String json) {
        try {
            if (!sse.terminated()) {
                sse.sendEvent("frame", json);
            } else {
                sseClients.remove(sse);
            }
        } catch (RuntimeException ex) {
            sseClients.remove(sse);
        }
    }
}
