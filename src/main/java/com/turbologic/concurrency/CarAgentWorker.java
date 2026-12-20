package com.turbologic.concurrency;

import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RuleEngine;
import com.turbologic.shared.StrategyAdvisor;
import com.turbologic.shared.VetoedActionRecord;
import com.turbologic.sim.CarTickResult;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.strategy.PitWindowPlan;
import com.turbologic.strategy.RecursivePitPlanner;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Autonomous per-car control worker executing one car's hybrid agentic loop
 * ({@code Perceive -> Reason -> Verify/Guardrail -> Act}) on a background worker thread
 * and publishing immutable updates to {@link RaceControlStore}.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * All collaborator references are {@code private final} thread-safe objects
 * ({@link SilverstoneTelemetrySimulator}, {@link RuleEngine}, {@link RecursivePitPlanner},
 * {@link RaceControlStore}). Per-worker lifecycle and diagnostic fields use {@link AtomicBoolean},
 * {@link AtomicLong}, and {@code volatile} references, while the private final
 * {@link ReentrantLock} {@code publicationLock} serializes {@link #deactivate()} against the
 * Act-phase publication block in {@link #executeSingleCycle()} (never held during slow LLM or
 * rule-evaluation work). Lock acquisition follows the strict deadlock-free hierarchy:
 * {@code CarAgentPool.lifecycleLock -> CarAgentWorker.publicationLock -> {simulator.lock, raceStore.lock}}.
 */
public final class CarAgentWorker implements Runnable {

    private static final AdvisorProposal DISABLED_PROPOSAL = new AdvisorProposal(
            false,
            "BYPASSED",
            "Middle StrategyAdvisor hook disabled; TurboDSL operating directly.",
            "DISABLED",
            0L
    );

    private final String carId;
    private final SilverstoneTelemetrySimulator simulator;
    private final RuleEngine ruleEngine;
    private final RecursivePitPlanner pitPlanner;
    private final RaceControlStore raceStore;
    private final Supplier<StrategyAdvisor> strategyAdvisorSupplier;

    private final ReentrantLock publicationLock = new ReentrantLock();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final AtomicLong completedCycles = new AtomicLong(0L);
    private volatile String lastWorkerThreadName = "unscheduled";
    private volatile AdvisorProposal cachedAdvisorProposal = DISABLED_PROPOSAL;
    private volatile String lastTrackFlag = "GREEN";
    private volatile boolean lastPitOpen = true;

    /**
     * Constructs a {@code CarAgentWorker} bound to {@code carId}.
     *
     * <p><b>Preconditions:</b> {@code carId} is non-null and non-blank; {@code simulator},
     * {@code ruleEngine}, {@code pitPlanner}, {@code raceStore}, and {@code strategyAdvisorSupplier}
     * are non-null (the supplier itself may return {@code null} when no advisor is configured).
     * <p><b>Postconditions:</b> The worker starts active with {@code getCompletedCycles() == 0}.
     *
     * @param carId                   unique identifier of the car managed by this worker
     * @param simulator               thread-safe Silverstone telemetry simulator
     * @param ruleEngine              deterministic TurboDSL (or stub) rule engine
     * @param pitPlanner              stateless recursive pit-window planner
     * @param raceStore               thread-safe multi-car race control store
     * @param strategyAdvisorSupplier supplier returning the current optional {@link StrategyAdvisor}
     * @throws NullPointerException     if any required parameter is null
     * @throws IllegalArgumentException if {@code carId} is blank
     */
    public CarAgentWorker(
            String carId,
            SilverstoneTelemetrySimulator simulator,
            RuleEngine ruleEngine,
            RecursivePitPlanner pitPlanner,
            RaceControlStore raceStore,
            Supplier<StrategyAdvisor> strategyAdvisorSupplier
    ) {
        Objects.requireNonNull(carId, "carId must not be null");
        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }
        this.carId = carId;
        this.simulator = Objects.requireNonNull(simulator, "simulator must not be null");
        this.ruleEngine = Objects.requireNonNull(ruleEngine, "ruleEngine must not be null");
        this.pitPlanner = Objects.requireNonNull(pitPlanner, "pitPlanner must not be null");
        this.raceStore = Objects.requireNonNull(raceStore, "raceStore must not be null");
        this.strategyAdvisorSupplier = Objects.requireNonNull(
                strategyAdvisorSupplier, "strategyAdvisorSupplier must not be null");
    }

    /**
     * Executes one complete {@code Perceive -> Reason -> Verify/Guardrail -> Act} control cycle
     * for this car and publishes the resulting immutable {@link CarStateSnapshot} to {@link RaceControlStore}.
     *
     * <p><b>Preconditions:</b> This worker is active and {@code carId} is present in the simulator.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>If active, advances telemetry, evaluates rules, applies approved actions, updates
     *       {@code raceStore}, increments {@link #getCompletedCycles()}, and returns the published snapshot.</li>
     *   <li>If deactivated prior to completion, skips store mutation and returns {@link Optional#empty()}.</li>
     * </ul>
     *
     * @return an {@link Optional} containing the published {@link CarStateSnapshot}, or empty if deactivated
     */
    public Optional<CarStateSnapshot> executeSingleCycle() {
        if (!active.get()) {
            return Optional.empty();
        }
        lastWorkerThreadName = Thread.currentThread().getName();

        // 1. Perceive
        CarTickResult tick = simulator.advanceCarTick(carId);
        Map<String, Object> telemetry = tick.telemetrySnapshot();
        String radioTag = String.valueOf(telemetry.get("radio.tag"));

        // 2. Reason (event-triggered optional middle StrategyAdvisor + RecursivePitPlanner)
        AdvisorProposal advisorProposal = evaluateAdvisorIfTriggered(tick, radioTag);
        PitWindowPlan recursivePlan = pitPlanner.planFromTelemetry(tick.lap(), telemetry);

        // 3. Verify & Guardrail (deterministic SAFETY-before-STRATEGY rule evaluation)
        EvaluationReport report = ruleEngine.evaluate(telemetry);

        // 4. Act (atomically guard active check, actuation, and RaceControlStore publication)
        publicationLock.lock();
        try {
            if (!active.get()) {
                return Optional.empty();
            }

            simulator.applyApprovedActions(carId, report);
            CarStateSnapshot snapshot = new CarStateSnapshot(
                    tick.carId(),
                    tick.driverCode(),
                    tick.lap(),
                    tick.trackProgress(),
                    tick.inPit(),
                    telemetry,
                    report,
                    advisorProposal,
                    tick.latestRadio(),
                    recursivePlan,
                    System.currentTimeMillis()
            );

            raceStore.updateTrackStatus(simulator.getTrackStatus());
            raceStore.updateCarState(snapshot);
            assert active.get() : "Worker thread sync violation: deactivated worker "
                    + carId + " published stale snapshot to RaceControlStore";
            recordNotableEvents(report);

            completedCycles.incrementAndGet();
            return Optional.of(snapshot);
        } finally {
            publicationLock.unlock();
        }
    }

    /**
     * Entry point invoked periodically by {@link CarAgentPool}'s {@code ScheduledExecutorService}.
     * Catches unexpected runtime faults and logs them to {@link RaceControlStore} so the
     * periodic scheduler never silently terminates a car's worker task.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Executes one cycle when active, or records an {@code ERROR} event on failure.
     */
    @Override
    public void run() {
        if (!active.get()) {
            return;
        }
        try {
            executeSingleCycle();
        } catch (IllegalArgumentException ex) {
            // Expected transient condition if car was just scaled down concurrently
            if (active.get()) {
                raceStore.recordEvent(carId, "ERROR", "Worker cycle aborted: " + ex.getMessage());
            }
        } catch (RuntimeException ex) {
            if (active.get()) {
                raceStore.recordEvent(carId, "ERROR", "Worker cycle failed: " + ex.getMessage());
            }
        }
    }

    /**
     * Marks this worker inactive under {@code publicationLock}, waiting for any in-flight Act-phase
     * store publication to finish so no subsequent stale snapshot can ever be written to
     * {@link RaceControlStore} after this method returns.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isActive() == false} and no in-flight Act-phase publication
     * from this worker remains active.
     */
    public void deactivate() {
        publicationLock.lock();
        try {
            active.set(false);
        } finally {
            publicationLock.unlock();
        }
    }

    /**
     * Reports whether this worker is still active.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} until {@link #deactivate()} is called.
     *
     * @return {@code true} if active
     */
    public boolean isActive() {
        return active.get();
    }

    /**
     * Returns the identifier of the car managed by this worker.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null, non-blank car ID.
     *
     * @return car identifier
     */
    public String getCarId() {
        return carId;
    }

    /**
     * Returns the total number of completed control cycles executed by this worker.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is {@code >= 0}.
     *
     * @return completed cycle count
     */
    public long getCompletedCycles() {
        return completedCycles.get();
    }

    /**
     * Returns a diagnostic label showing this car's ID, last executing worker thread name,
     * and completed cycle count for the Pit-Wall UI.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null, non-blank status string.
     *
     * @return formatted worker thread diagnostic string
     */
    public String getWorkerStatusLabel() {
        return carId + "@" + lastWorkerThreadName + " (cycles=" + completedCycles.get() + ")";
    }

    private AdvisorProposal evaluateAdvisorIfTriggered(CarTickResult tick, String radioTag) {
        if (!raceStore.isMiddleAdvisorEnabled()) {
            cachedAdvisorProposal = DISABLED_PROPOSAL;
            return DISABLED_PROPOSAL;
        }
        StrategyAdvisor advisor = strategyAdvisorSupplier.get();
        if (advisor == null) {
            cachedAdvisorProposal = DISABLED_PROPOSAL;
            return DISABLED_PROPOSAL;
        }

        boolean trackStateChanged = !lastTrackFlag.equals(tick.trackStatus().flag())
                || lastPitOpen != tick.trackStatus().pitOpen();
        boolean eventTriggered = completedCycles.get() == 0L
                || tick.lapCompleted()
                || !"NONE".equals(radioTag)
                || trackStateChanged
                || !cachedAdvisorProposal.enabled();

        lastTrackFlag = tick.trackStatus().flag();
        lastPitOpen = tick.trackStatus().pitOpen();

        if (eventTriggered) {
            cachedAdvisorProposal = advisor.advise(carId, tick.telemetrySnapshot(), radioTag);
        }
        return cachedAdvisorProposal;
    }

    private void recordNotableEvents(EvaluationReport report) {
        for (VetoedActionRecord vetoed : report.vetoedActions()) {
            raceStore.recordEvent(
                    carId,
                    "SAFETY_VETO",
                    "Veto [" + vetoed.blockedByVeto() + "] blocked " + vetoed.actionType()
                            + " from " + vetoed.ruleName()
            );
        }
        for (ActionRecord executed : report.executedActions()) {
            if ("PROPOSE_PIT".equals(executed.actionType())) {
                raceStore.recordEvent(
                        carId,
                        "PIT_CALL",
                        "Approved pit stop (" + String.join(", ", executed.arguments())
                                + ") via " + executed.ruleName()
                );
            }
        }
    }
}
