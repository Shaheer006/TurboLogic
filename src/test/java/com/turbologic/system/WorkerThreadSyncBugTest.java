package com.turbologic.system;

import com.turbologic.concurrency.CarAgentPool;
import com.turbologic.concurrency.CarAgentWorker;
import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.GridFrameSnapshot;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.concurrency.RaceEventRecord;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.RuleEngine;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.sim.StubRuleEngine;
import com.turbologic.strategy.RecursivePitPlanner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SE314 Bug Fix Sprint #2 reproduction and regression test suite for worker-thread
 * synchronization during dynamic car-pool scaling ({@code bugfix/worker-thread-sync}).
 *
 * <p><b>Testing Strategy:</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>Concurrent {@link CarAgentWorker#deactivate()} + {@link RaceControlStore#retainOnlyCars(Set)}
 *           interleaved with an in-flight {@link CarAgentWorker#executeSingleCycle()} publication
 *           immediately after {@code ruleEngine.evaluate(...)} returns.</li>
 *       <li>Live multi-threaded {@link CarAgentPool#scaleCarCount(int)} downscaling ({@code 8 -> 2})
 *           under realistic rule-evaluation timing, verifying zero zombie car resurrection, zero
 *           torn {@link GridFrameSnapshot} frames, and zero spurious {@code ERROR} events from
 *           premature simulator eviction.</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values:</b> maximum-to-minimum pool scale transition ({@code 8 -> 2} cars)
 *       at minimum valid tick interval ({@code 10 ms}) with JVM assertions ({@code -ea}) enabled.</li>
 * </ul>
 */
class WorkerThreadSyncBugTest {

    /**
     * Reproduces the check-then-act (TOCTOU) zombie publication race between
     * {@link CarAgentWorker#executeSingleCycle()} and {@link CarAgentWorker#deactivate()} /
     * {@link RaceControlStore#retainOnlyCars(Set)}.
     *
     * <p>The {@link RuleEngine} decorator signals the coordinator right as {@code evaluate(...)}
     * returns, landing {@code deactivate()} + {@code retainOnlyCars(...)} directly inside the
     * unsynchronized window between {@code if (!active.get())} and
     * {@code raceStore.updateCarState(snapshot)}. Under {@code -ea}, the runtime assertion inside
     * {@code CarAgentWorker.executeSingleCycle()} catches the stale publication immediately.
     */
    @Test
    void deactivatedWorkerMustNeverPublishStaleSnapshotAfterRetainOnlyCars() throws Exception {
        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            for (int trial = 0; trial < 400; trial++) {
                final int trialNum = trial;
                SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(4);
                StubRuleEngine delegate = new StubRuleEngine();
                RecursivePitPlanner planner = new RecursivePitPlanner();
                RaceControlStore store = new RaceControlStore(50);

                CountDownLatch evaluateReturning = new CountDownLatch(1);
                RuleEngine signalingEngine = new RuleEngine() {
                    @Override
                    public EvaluationReport evaluate(Map<String, Object> telemetrySnapshot) {
                        EvaluationReport report = delegate.evaluate(telemetrySnapshot);
                        evaluateReturning.countDown();
                        return report;
                    }

                    @Override
                    public ReloadResult reloadRules(String dslSourceText) {
                        return delegate.reloadRules(dslSourceText);
                    }

                    @Override
                    public String getCurrentRulesSource() {
                        return delegate.getCurrentRulesSource();
                    }

                    @Override
                    public int getLoadedRuleCount() {
                        return delegate.getLoadedRuleCount();
                    }
                };

                CarAgentWorker worker = new CarAgentWorker(
                        "CAR-04", simulator, signalingEngine, planner, store, () -> null);

                AtomicReference<Throwable> workerFailure = new AtomicReference<>();
                Future<?> workerFuture = runner.submit(() -> {
                    try {
                        worker.executeSingleCycle();
                    } catch (Throwable t) {
                        workerFailure.set(t);
                    }
                });

                assertTrue(evaluateReturning.await(2, TimeUnit.SECONDS));
                // Vary tiny nanosecond offset across trials to sweep the post-evaluate TOCTOU window
                long spinNanos = (trial % 25) * 400L;
                long until = System.nanoTime() + spinNanos;
                while (System.nanoTime() < until) {
                    Thread.onSpinWait();
                }

                // Evict CAR-04 while its worker thread is transitioning into Phase 4 (Act)
                worker.deactivate();
                store.retainOnlyCars(Set.of("CAR-01", "CAR-02"));

                workerFuture.get(5, TimeUnit.SECONDS);

                Throwable failure = workerFailure.get();
                assertNull(failure, () -> "Runtime assertion or worker error caught on trial "
                        + trialNum + ": " + failure);
                assertTrue(store.getCarState("CAR-04").isEmpty(),
                        "Zombie car CAR-04 was resurrected in RaceControlStore after eviction on trial " + trialNum);
            }
        } finally {
            runner.shutdownNow();
        }
    }

    /**
     * Reproduces torn {@link GridFrameSnapshot} frames and premature simulator-eviction errors
     * when scaling a live multi-threaded {@link CarAgentPool} from 8 cars down to 2 cars under
     * realistic multi-millisecond rule evaluation.
     */
    @Test
    void rapidPoolScaleDownPreservesGridMembershipAndAvoidsPrematureEvictionErrors() throws Exception {
        SilverstoneTelemetrySimulator simulator = new SilverstoneTelemetrySimulator(8);
        StubRuleEngine delegate = new StubRuleEngine();
        RuleEngine realisticLatencyEngine = new RuleEngine() {
            @Override
            public EvaluationReport evaluate(Map<String, Object> telemetrySnapshot) {
                EvaluationReport report = delegate.evaluate(telemetrySnapshot);
                // Simulate realistic ~3 ms DSL/visitor evaluation work
                long end = System.nanoTime() + 3_000_000L;
                while (System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
                return report;
            }

            @Override
            public ReloadResult reloadRules(String dslSourceText) {
                return delegate.reloadRules(dslSourceText);
            }

            @Override
            public String getCurrentRulesSource() {
                return delegate.getCurrentRulesSource();
            }

            @Override
            public int getLoadedRuleCount() {
                return delegate.getLoadedRuleCount();
            }
        };

        RecursivePitPlanner planner = new RecursivePitPlanner();
        RaceControlStore store = new RaceControlStore(200);
        Set<String> minGrid = Set.of("CAR-01", "CAR-02");

        try (CarAgentPool pool = new CarAgentPool(
                simulator, realisticLatencyEngine, planner, store, null, 8, 10L)) {
            pool.start();

            for (int round = 0; round < 20; round++) {
                pool.scaleCarCount(8);
                Thread.sleep(12L);

                pool.scaleCarCount(2);
                // Allow any unsynchronized in-flight removed worker to finish its stale write
                Thread.sleep(12L);

                GridFrameSnapshot frame = store.captureGridFrame(pool.getActiveWorkerThreads());
                for (CarStateSnapshot car : frame.cars()) {
                    assertTrue(minGrid.contains(car.carId()),
                            "Torn GridFrameSnapshot on round " + round + ": zombie car "
                                    + car.carId() + " present after scaleCarCount(2)");
                }
                assertTrue(frame.cars().size() <= 2,
                        "Expected at most 2 cars after scaleCarCount(2), got " + frame.cars().size());

                List<RaceEventRecord> errorEvents = store.getEventHistory().stream()
                        .filter(e -> "ERROR".equals(e.category()))
                        .toList();
                assertTrue(errorEvents.isEmpty(),
                        "Unexpected worker ERROR events during scale-down on round " + round + ": " + errorEvents);
            }

            pool.stop();
        }
    }
}
