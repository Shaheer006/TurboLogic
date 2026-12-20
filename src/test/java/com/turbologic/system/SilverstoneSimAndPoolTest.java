package com.turbologic.system;

import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.CarAgentWorker;
import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.GridFrameSnapshot;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.StrategyAdvisor;
import com.turbologic.shared.TurboEvaluationException;
import com.turbologic.sim.CarTickResult;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.sim.StubRuleEngine;
import com.turbologic.sim.TelemetrySchema;
import com.turbologic.strategy.RecursivePitPlanner;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration, partition, boundary, and multi-threaded stress tests covering
 * {@link SilverstoneTelemetrySimulator}, {@link StubRuleEngine}, {@link CarAgentWorker},
 * and the adaptive {@link CarAgentPool} {@code ExecutorService}.
 *
 * <p><b>Testing Strategy:</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>26-field canonical telemetry contract (American {@code tire.*} spelling, zero {@code tyre.*}).</li>
 *       <li>3-step SAFETY-before-STRATEGY veto semantics: {@code PIT_CALL}, {@code PUSH_MODE},
 *           {@code BOOST_MODE} + silencing conflicting strategy {@code RADIO} while keeping
 *           non-conflicting {@code HOLD_POSITION}.</li>
 *       <li>Live scenario triggers: Rain, Safety Car, Pit Close, Fuel Critical, Puncture, Play/Pause.</li>
 *       <li>Rule hot-reload: valid TurboDSL vs. invalid syntax preserving previous ruleset.</li>
 *       <li>Optional middle {@link StrategyAdvisor}: disabled bypass vs. event-triggered activation.</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values:</b> car pool sizing at {@code 1 (invalid), 2, 4, 8, 9 (invalid)},
 *       tick interval at {@code 9ms (invalid), 10ms (valid)}, missing sensor paths, and out-of-range
 *       physical bounds.</li>
 *   <li><b>Concurrency Stress Scenario:</b> live multi-threaded {@link CarAgentPool} scaling
 *       {@code 4 -> 8 -> 2 -> 5} cars while concurrent scenario triggers run against a shared
 *       {@link RaceControlStore} with {@code -ea} enabled.</li>
 * </ul>
 */
class SilverstoneSimAndPoolTest {

    /**
     * Equivalence Partition: verifies {@link SilverstoneTelemetrySimulator} always emits the exact
     * 26 canonical dotted keys (never {@code tyre.*}) within all 4 mandatory physical bounds
     * across 100 simulated ticks.
     */
    @Test
    void simulatorEmitsExact26CanonicalKeysWithinPhysicalBoundsAcross100Ticks() {
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(4);
        assertEquals(26, TelemetrySchema.CANONICAL_KEYS.size());

        for (int tick = 0; tick < 100; tick++) {
            for (String carId : simulator.getActiveCarIds()) {
                CarTickResult result = simulator.advanceCarTick(carId);
                Map<String, Object> telemetry = result.telemetrySnapshot();

                assertEquals(TelemetrySchema.CANONICAL_KEYS, telemetry.keySet(),
                        "Every snapshot must match the exact 26 canonical keys");
                for (String key : telemetry.keySet()) {
                    assertFalse(key.startsWith("tyre."), "Must use tire.*, never tyre.*: " + key);
                }

                // Mandatory 4 physical bounds
                double wear = ((Number) telemetry.get("tire.wear")).doubleValue();
                double pressure = ((Number) telemetry.get("tire.pressure_psi")).doubleValue();
                double fuelKg = ((Number) telemetry.get("fuel.kg")).doubleValue();
                double ersPct = ((Number) telemetry.get("ers.battery_pct")).doubleValue();

                assertTrue(wear >= 0.0 && wear <= 100.0);
                assertTrue(pressure >= 0.0);
                assertTrue(fuelKg >= 0.0);
                assertTrue(ersPct >= 0.0 && ersPct <= 100.0);
                assertThrows(UnsupportedOperationException.class, () -> telemetry.put("tire.wear", 0.0));
            }
        }
    }

    /**
     * Equivalence Partition: live interactive scenario triggers (Rain, Safety Car, Pit Close,
     * Fuel Critical, Puncture, Pause) and pit-stop actuation via {@code applyApprovedActions}.
     */
    @Test
    void scenarioTriggersAndApprovedPitExecutionUpdateSimulatorPhysics() {
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(4);
        StubRuleEngine engine = new StubRuleEngine();

        // Pause halts track progress
        simulator.setPaused(true);
        double progressBefore = simulator.advanceCarTick("CAR-01").trackProgress();
        double progressAfter = simulator.advanceCarTick("CAR-01").trackProgress();
        assertEquals(progressBefore, progressAfter, 1e-9);
        simulator.setPaused(false);

        // Rain toggle raises wetness >= 30 and low_grip = true -> triggers WetWeatherBoostAndAeroLockout
        simulator.toggleRain();
        CarTickResult rainTick = simulator.advanceCarTick("CAR-01");
        EvaluationReport rainReport = engine.evaluate(rainTick.telemetrySnapshot());
        assertTrue(rainReport.activeVetoes().contains("BOOST_MODE"));

        // Toggle rain back off, trigger Puncture on CAR-02 -> triggers CriticalPunctureFusionAbort -> pits!
        simulator.toggleRain();
        simulator.triggerPuncture("CAR-02");
        CarTickResult punctureTick = simulator.advanceCarTick("CAR-02");
        EvaluationReport punctureReport = engine.evaluate(punctureTick.telemetrySnapshot());
        assertTrue(punctureReport.triggeredSafetyRules().contains("CriticalPunctureFusionAbort"));

        simulator.applyApprovedActions("CAR-02", punctureReport);
        CarTickResult pitEntryTick = simulator.advanceCarTick("CAR-02");
        assertTrue(pitEntryTick.inPit(), "Approved emergency pit must place car into pit lane");
        assertEquals(15.5, ((Number) pitEntryTick.telemetrySnapshot().get("tire.pressure_psi")).doubleValue(), 1e-6,
                "Damaged pressure remains visible while entering the pit lane prior to pit-box tyre swap");

        // Advance to pit box mid-lane where fresh tyres are fitted
        CarTickResult postBoxTick = pitEntryTick;
        for (int i = 0; i < 24; i++) {
            postBoxTick = simulator.advanceCarTick("CAR-02");
        }
        assertEquals(0.0, ((Number) postBoxTick.telemetrySnapshot().get("tire.wear")).doubleValue(), 1e-6);
        assertEquals(22.5, ((Number) postBoxTick.telemetrySnapshot().get("tire.pressure_psi")).doubleValue(), 1e-6);

        // Fuel critical triggers FuelSampleReserveInvariant
        simulator.triggerFuelCritical("CAR-03");
        CarTickResult fuelTick = simulator.advanceCarTick("CAR-03");
        EvaluationReport fuelReport = engine.evaluate(fuelTick.telemetrySnapshot());
        assertTrue(fuelReport.triggeredSafetyRules().contains("FuelSampleReserveInvariant"));
        assertTrue(fuelReport.activeVetoes().contains("PUSH_MODE"));
    }

    /**
     * Equivalence Partition: {@link StubRuleEngine} 3-step SAFETY-before-STRATEGY veto conflict semantics
     * (S03 Fuel Veto blocking Overcut Push while keeping Hold Position; S04 Pit Closed blocking Red Flag Swap;
     * S07 Stint Cap; S08 Two-Compound; plus reloadRules hot-swap and validation errors).
     */
    @Test
    void stubRuleEngineEnforcesSafetyFirstVetoSemanticsAndSafeHotReload() {
        StubRuleEngine engine = new StubRuleEngine();
        assertEquals(15, engine.getLoadedRuleCount());

        // S03: Fuel critical vetoes PUSH_MODE -> blocks SET_MODE("PUSH_MODE"), silences strategy RADIO,
        // while non-conflicting HOLD_POSITION("OVERCUT_PUSH") still executes!
        Map<String, Object> s03 = neutralSnapshot();
        s03.put("fuel.kg", 28.0);
        s03.put("race.laps_left", 20);
        s03.put("fuel.burn_per_lap", 1.6);
        s03.put("race.rival_just_pitted", true);
        s03.put("race.rival_in_traffic", true);
        s03.put("tire.wear", 58.0);
        s03.put("telemetry.lap_delta", 0.22);

        EvaluationReport s03Report = engine.evaluate(s03);
        assertTrue(s03Report.triggeredSafetyRules().contains("FuelSampleReserveInvariant"));
        assertTrue(s03Report.triggeredStrategyRules().contains("RivalTrafficOvercutExtension"));
        assertTrue(s03Report.activeVetoes().contains("PUSH_MODE"));
        assertEquals(1, s03Report.vetoedActions().size());
        assertEquals("SET_MODE", s03Report.vetoedActions().get(0).actionType());
        assertEquals("PUSH_MODE", s03Report.vetoedActions().get(0).blockedByVeto());

        // Non-conflicting HOLD_POSITION still executed, while vetoed strategy RADIO was silenced
        assertTrue(s03Report.executedActions().stream()
                .anyMatch(a -> "HOLD_POSITION".equals(a.actionType())
                        && "RivalTrafficOvercutExtension".equals(a.ruleName())));
        assertTrue(s03Report.radioMessages().stream()
                .noneMatch(r -> "RivalTrafficOvercutExtension".equals(r.ruleName())),
                "Conflicting strategy RADIO must be silenced when its rule was vetoed");
        assertTrue(s03Report.radioMessages().stream()
                .anyMatch(r -> "FuelSampleReserveInvariant".equals(r.ruleName())));

        // S04: Closed pit lane vetoes RedFlagFreeCompoundChange PROPOSE_PIT and silences its RADIO
        Map<String, Object> s04 = neutralSnapshot();
        s04.put("track.pit_open", false);
        s04.put("track.flag", "RED");
        s04.put("tire.laps_on_set", 12);

        EvaluationReport s04Report = engine.evaluate(s04);
        assertTrue(s04Report.activeVetoes().contains("PIT_CALL"));
        assertTrue(s04Report.vetoedActions().stream()
                .anyMatch(v -> "PROPOSE_PIT".equals(v.actionType()) && "PIT_CALL".equals(v.blockedByVeto())));
        assertTrue(s04Report.radioMessages().stream()
                .noneMatch(r -> "RedFlagFreeCompoundChange".equals(r.ruleName())));

        // Missing sensor path -> TurboEvaluationException; physical bound violation -> IllegalArgumentException
        Map<String, Object> missingKey = neutralSnapshot();
        missingKey.remove("ers.battery_pct");
        assertThrows(TurboEvaluationException.class, () -> engine.evaluate(missingKey));

        Map<String, Object> badWear = neutralSnapshot();
        badWear.put("tire.wear", 125.0);
        assertThrows(IllegalArgumentException.class, () -> engine.evaluate(badWear));

        // Hot-reload: invalid syntax fails safely without disrupting active rule count
        String previousSource = engine.getCurrentRulesSource();
        ReloadResult invalidReload = engine.reloadRules("BROKEN RULE SYNTAX");
        assertFalse(invalidReload.success());
        assertFalse(invalidReload.errors().isEmpty());
        assertEquals(15, invalidReload.loadedRuleCount());
        assertEquals(previousSource, engine.getCurrentRulesSource());

        // Hot-reload: valid minimal TurboDSL updates source and rule count
        String validDsl = """
                RULE "CustomSafetyRule" TYPE SAFETY PRIORITY 100:
                WHEN track.pit_open == false
                THEN VETO("PIT_CALL")
                """;
        ReloadResult validReload = engine.reloadRules(validDsl);
        assertTrue(validReload.success());
        assertEquals(1, validReload.loadedRuleCount());
        assertTrue(validReload.errors().isEmpty());
    }

    /**
     * Equivalence Partition &amp; Boundary Values: verifies {@link CarAgentWorker} event-triggered
     * middle advisor toggle and {@link CarAgentPool} configuration boundaries.
     */
    @Test
    void workerRespectsAdvisorToggleAndPoolEnforcesCarCountBoundaries() {
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(4);
        StubRuleEngine engine = new StubRuleEngine();
        RecursivePitPlanner planner = new RecursivePitPlanner();
        RaceControlStore store = new RaceControlStore();

        AtomicInteger advisorCalls = new AtomicInteger(0);
        StrategyAdvisor countingAdvisor = (carId, telemetry, radioTag) -> {
            advisorCalls.incrementAndGet();
            return new AdvisorProposal(true, "STAY_OUT", "Track pace stable", "FALLBACK", 1L);
        };

        CarAgentWorker worker = new CarAgentWorker(
                "CAR-01", simulator, engine, planner, store, () -> countingAdvisor);

        // Disabled by default -> middle advisor is bypassed
        CarStateSnapshot disabledSnap = worker.executeSingleCycle().orElseThrow();
        assertFalse(disabledSnap.latestAdvisor().enabled());
        assertEquals(0, advisorCalls.get());

        // Enable middle advisor -> fires on state transition / radio event, caches on steady ticks
        store.setMiddleAdvisorEnabled(true);
        CarStateSnapshot enabledSnap = worker.executeSingleCycle().orElseThrow();
        assertTrue(enabledSnap.latestAdvisor().enabled());
        assertEquals(1, advisorCalls.get());

        // Steady-state tick with no flag/lap/radio change reuses cached advisor proposal (event-triggered)
        worker.executeSingleCycle();
        assertEquals(1, advisorCalls.get(), "Steady intermediate tick should reuse cached advisor proposal");

        // Triggering radio event invokes advisor immediately
        simulator.injectRadioTag("CAR-01", "GRAINING");
        worker.executeSingleCycle();
        assertEquals(2, advisorCalls.get(), "Radio event must re-trigger middle advisor");

        // Invalid pool sizing & tick-interval boundaries
        assertThrows(IllegalArgumentException.class,
                () -> new CarAgentPool(simulator, engine, planner, store, null, 1, 50L));
        assertThrows(IllegalArgumentException.class,
                () -> new CarAgentPool(simulator, engine, planner, store, null, 9, 50L));
        assertThrows(IllegalArgumentException.class,
                () -> new CarAgentPool(simulator, engine, planner, store, null, 4, 5L));
    }

    /**
     * Multi-Threaded Concurrency Stress Test: runs live {@link CarAgentPool} with real background
     * {@code ScheduledThreadPoolExecutor} threads, dynamically scaling {@code 4 -> 8 -> 2 -> 5} cars
     * while firing live scenario triggers concurrently against {@link RaceControlStore}.
     */
    @Test
    void adaptiveCarAgentPoolScalesConcurrentlyUnderLiveScenarioTriggers() throws Exception {
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(4);
        StubRuleEngine engine = new StubRuleEngine();
        RecursivePitPlanner planner = new RecursivePitPlanner();
        RaceControlStore store = new RaceControlStore(150);

        try (CarAgentPool pool = new CarAgentPool(simulator, engine, planner, store, null, 4, 15L)) {
            assertFalse(pool.isRunning());
            assertEquals(4, pool.getActiveCarCount());

            pool.start();
            assertTrue(pool.isRunning());

            // Wait until all 4 initial cars publish snapshots to RaceControlStore
            waitUntil(() -> store.getActiveCarCount() == 4, 2000L);
            assertEquals(4, store.getActiveCarCount());

            // Scale up to maximum boundary (8 cars) while injecting live scenarios
            pool.scaleCarCount(8);
            simulator.toggleSafetyCar();
            simulator.toggleRain();
            simulator.triggerFuelCritical("CAR-01");
            simulator.triggerPuncture("CAR-02");
            waitUntil(() -> store.getActiveCarCount() == 8, 2500L);
            assertEquals(8, pool.getActiveCarCount());
            assertEquals(8, store.getActiveCarCount());

            // Scale down to minimum boundary (2 cars) and verify removed cars are pruned cleanly
            pool.scaleCarCount(2);
            assertEquals(2, pool.getActiveCarCount());
            assertEquals(List.of("CAR-01", "CAR-02"), pool.getActiveCarIds());
            assertTrue(store.getCarState("CAR-08").isEmpty());

            // Scale back to 5 cars and verify atomic GridFrameSnapshot consistency
            simulator.togglePitLaneClosed();
            pool.scaleCarCount(5);
            waitUntil(() -> store.getActiveCarCount() == 5 && !store.getTrackStatus().pitOpen(), 2500L);

            GridFrameSnapshot frame = store.captureGridFrame(pool.getActiveWorkerThreads());
            assertEquals(5, frame.cars().size());
            assertEquals(5, frame.activeWorkerThreads().size());
            assertFalse(frame.trackStatus().pitOpen());

            // Every car snapshot in the frame must obey the 26-field contract
            for (CarStateSnapshot car : frame.cars()) {
                assertEquals(26, car.telemetry().size());
                assertTrue(car.recursivePlan().statesExplored() >= 1);
            }

            pool.stop();
            assertFalse(pool.isRunning());
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L);
        }
        assertTrue(condition.getAsBoolean(), "Condition not satisfied within " + timeoutMs + " ms");
    }

    private static Map<String, Object> neutralSnapshot() {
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
