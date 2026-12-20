package com.turbologic.concurrency;

import com.turbologic.shared.RuleEngine;
import com.turbologic.shared.StrategyAdvisor;
import com.turbologic.sim.SilverstoneTelemetrySimulator;
import com.turbologic.strategy.RecursivePitPlanner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Adaptive multi-threaded {@code ExecutorService} manager coordinating {@code N} concurrent
 * {@link CarAgentWorker} tasks (default {@value #DEFAULT_CARS}, dynamically scalable from
 * {@value #MIN_CARS} to {@value #MAX_CARS} cars via {@code TURBOLOGIC_CARS} or live UI controls).
 *
 * <p><b>Abstraction Function (AF):</b><br>
 * Represents a live concurrent execution pool supervising {@code activeCarCount} independent
 * car workers mapped in {@code workers} (and their scheduled tasks in {@code scheduledTasks}
 * when {@code running == true}), backed by a resizable {@link ScheduledThreadPoolExecutor}.
 *
 * <p><b>Representation Invariant (RI):</b>
 * <ul>
 *   <li>{@code MIN_CARS <= activeCarCount <= MAX_CARS} and {@code tickIntervalMs >= 10}.</li>
 *   <li>{@code workers.size() == activeCarCount} with no null keys or null values.</li>
 *   <li>If {@code running == true}, {@code executor != null && !executor.isShutdown()} and
 *       {@code scheduledTasks.keySet().equals(workers.keySet())}.</li>
 *   <li>If {@code running == false}, {@code scheduledTasks.isEmpty()}.</li>
 * </ul>
 *
 * <p><b>Safety from Rep Exposure:</b><br>
 * All internal maps, locks, and executor references are {@code private final} (or private).
 * Public getters return immutable copies via {@link List#copyOf(java.util.Collection)}.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * Lifecycle transitions ({@link #start()}, {@link #scaleCarCount(int)}, {@link #stop()}) and
 * diagnostic queries are serialized by the private final {@link ReentrantLock} {@code lifecycleLock},
 * while the optional {@code strategyAdvisor} field is {@code volatile} for lock-free reads by
 * worker threads.
 */
public final class CarAgentPool implements AutoCloseable {

    /** Minimum supported concurrent car count. */
    public static final int MIN_CARS = SilverstoneTelemetrySimulator.MIN_CARS;

    /** Maximum supported concurrent car count. */
    public static final int MAX_CARS = SilverstoneTelemetrySimulator.MAX_CARS;

    /** Default concurrent car count when {@code TURBOLOGIC_CARS} is unset. */
    public static final int DEFAULT_CARS = 4;

    /** Default delay between consecutive ticks per car worker in milliseconds. */
    public static final long DEFAULT_TICK_INTERVAL_MS = 100L;

    private static final long MIN_TICK_INTERVAL_MS = 10L;

    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final SilverstoneTelemetrySimulator simulator;
    private final RuleEngine ruleEngine;
    private final RecursivePitPlanner pitPlanner;
    private final RaceControlStore raceStore;
    private final long tickIntervalMs;

    private final Map<String, CarAgentWorker> workers = new LinkedHashMap<>();
    private final Map<String, ScheduledFuture<?>> scheduledTasks = new LinkedHashMap<>();
    private final AtomicInteger threadSequence = new AtomicInteger(1);

    private volatile StrategyAdvisor strategyAdvisor;
    private ScheduledThreadPoolExecutor executor;
    private int activeCarCount;
    private boolean running;

    /**
     * Constructs an adaptive {@code CarAgentPool} using the configured {@code TURBOLOGIC_CARS}
     * environment variable (default {@value #DEFAULT_CARS}) and default tick interval
     * ({@value #DEFAULT_TICK_INTERVAL_MS} ms).
     *
     * <p><b>Preconditions:</b> {@code simulator}, {@code ruleEngine}, {@code pitPlanner},
     * and {@code raceStore} are non-null.
     * <p><b>Postconditions:</b> The pool is initialized in the stopped state with
     * {@code resolveConfiguredCarCount()} prepared workers and satisfies its RI.
     *
     * @param simulator  live Silverstone telemetry simulator
     * @param ruleEngine deterministic rule engine (stub or TurboDSL)
     * @param pitPlanner stateless recursive pit-window planner
     * @param raceStore  thread-safe multi-car race store
     * @throws NullPointerException if any required dependency is null
     */
    public CarAgentPool(
            SilverstoneTelemetrySimulator simulator,
            RuleEngine ruleEngine,
            RecursivePitPlanner pitPlanner,
            RaceControlStore raceStore
    ) {
        this(simulator, ruleEngine, pitPlanner, raceStore, null, resolveConfiguredCarCount(), DEFAULT_TICK_INTERVAL_MS);
    }

    /**
     * Constructs an adaptive {@code CarAgentPool} with explicit initial car count, tick interval,
     * and optional middle {@link StrategyAdvisor}.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code simulator}, {@code ruleEngine}, {@code pitPlanner}, and {@code raceStore} are non-null.</li>
     *   <li>{@code MIN_CARS <= initialCarCount <= MAX_CARS}.</li>
     *   <li>{@code tickIntervalMs >= 10}.</li>
     * </ul>
     * <p><b>Postconditions:</b> Prepares {@code initialCarCount} workers synchronized with
     * {@code simulator} and satisfies the RI in the stopped state.
     *
     * @param simulator       live Silverstone telemetry simulator
     * @param ruleEngine      deterministic rule engine
     * @param pitPlanner      stateless recursive pit-window planner
     * @param raceStore       thread-safe multi-car race store
     * @param strategyAdvisor optional middle-hook strategy advisor (may be {@code null})
     * @param initialCarCount initial number of concurrent cars in {@code [2, 8]}
     * @param tickIntervalMs  delay between worker cycles in milliseconds ({@code >= 10})
     * @throws NullPointerException     if any required dependency is null
     * @throws IllegalArgumentException if {@code initialCarCount} or {@code tickIntervalMs} is out of bounds
     */
    public CarAgentPool(
            SilverstoneTelemetrySimulator simulator,
            RuleEngine ruleEngine,
            RecursivePitPlanner pitPlanner,
            RaceControlStore raceStore,
            StrategyAdvisor strategyAdvisor,
            int initialCarCount,
            long tickIntervalMs
    ) {
        this.simulator = Objects.requireNonNull(simulator, "simulator must not be null");
        this.ruleEngine = Objects.requireNonNull(ruleEngine, "ruleEngine must not be null");
        this.pitPlanner = Objects.requireNonNull(pitPlanner, "pitPlanner must not be null");
        this.raceStore = Objects.requireNonNull(raceStore, "raceStore must not be null");
        if (initialCarCount < MIN_CARS || initialCarCount > MAX_CARS) {
            throw new IllegalArgumentException(
                    "initialCarCount must be in [" + MIN_CARS + ", " + MAX_CARS + "], got: " + initialCarCount);
        }
        if (tickIntervalMs < MIN_TICK_INTERVAL_MS) {
            throw new IllegalArgumentException(
                    "tickIntervalMs must be >= " + MIN_TICK_INTERVAL_MS + ", got: " + tickIntervalMs);
        }

        this.strategyAdvisor = strategyAdvisor;
        this.tickIntervalMs = tickIntervalMs;
        this.activeCarCount = initialCarCount;
        this.running = false;

        List<String> initialCarIds = simulator.ensureCarCount(initialCarCount);
        for (String carId : initialCarIds) {
            workers.put(carId, createWorker(carId));
        }
        assert checkRep();
    }

    /**
     * Resolves the default car count from the {@code TURBOLOGIC_CARS} environment variable,
     * falling back to {@value #DEFAULT_CARS} if unset, non-numeric, or outside {@code [2, 8]}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is always in {@code [MIN_CARS, MAX_CARS]}.
     *
     * @return validated initial car count
     */
    public static int resolveConfiguredCarCount() {
        String envValue = System.getenv("TURBOLOGIC_CARS");
        if (envValue == null || envValue.isBlank()) {
            return DEFAULT_CARS;
        }
        try {
            int parsed = Integer.parseInt(envValue.trim());
            if (parsed >= MIN_CARS && parsed <= MAX_CARS) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // Fall through to default
        }
        return DEFAULT_CARS;
    }

    /**
     * Starts the underlying {@link ScheduledThreadPoolExecutor} and schedules concurrent
     * {@link CarAgentWorker} tasks for every active car. Calling {@code start()} when already
     * running is a safe no-op.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isRunning() == true} and every active car has a scheduled worker task.
     */
    public void start() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            if (running) {
                return;
            }
            executor = createExecutor(activeCarCount);
            int index = 0;
            for (Map.Entry<String, CarAgentWorker> entry : workers.entrySet()) {
                long staggerDelayMs = index * 15L;
                ScheduledFuture<?> future = executor.scheduleWithFixedDelay(
                        entry.getValue(), staggerDelayMs, tickIntervalMs, TimeUnit.MILLISECONDS);
                scheduledTasks.put(entry.getKey(), future);
                index++;
            }
            running = true;
            raceStore.recordEvent(
                    "RACE_CONTROL",
                    "SCENARIO",
                    "Started adaptive CarAgentPool with " + activeCarCount + " concurrent workers"
            );
            assert checkRep();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Dynamically scales the concurrent car pool up or down to {@code newCarCount} cars
     * without interrupting surviving car workers.
     *
     * <p><b>Preconditions:</b> {@code MIN_CARS <= newCarCount <= MAX_CARS}.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>{@code getActiveCarCount() == newCarCount}.</li>
     *   <li>Removed cars are deactivated, cancelled, and pruned from {@link RaceControlStore}.</li>
     *   <li>Newly added cars are initialized and scheduled immediately if {@code isRunning()}.</li>
     * </ul>
     *
     * @param newCarCount desired number of concurrent cars in {@code [2, 8]}
     * @throws IllegalArgumentException if {@code newCarCount} is outside {@code [2, 8]}
     */
    public void scaleCarCount(int newCarCount) {
        if (newCarCount < MIN_CARS || newCarCount > MAX_CARS) {
            throw new IllegalArgumentException(
                    "newCarCount must be in [" + MIN_CARS + ", " + MAX_CARS + "], got: " + newCarCount);
        }
        lifecycleLock.lock();
        try {
            assert checkRep();
            if (newCarCount == activeCarCount) {
                return;
            }

            // When scaling down, deactivate removed workers BEFORE evicting them from simulator
            // and RaceControlStore so in-flight Act-phase publications drain cleanly with zero
            // zombie car resurrection and zero premature Unknown-carId simulator errors.
            if (newCarCount < activeCarCount) {
                List<String> existingOrdered = new ArrayList<>(workers.keySet());
                List<String> removedIds = existingOrdered.subList(newCarCount, existingOrdered.size());
                for (String removedId : removedIds) {
                    CarAgentWorker worker = workers.remove(removedId);
                    if (worker != null) {
                        worker.deactivate();
                    }
                    ScheduledFuture<?> future = scheduledTasks.remove(removedId);
                    if (future != null) {
                        future.cancel(false);
                    }
                }
            }

            List<String> targetCarIds = simulator.ensureCarCount(newCarCount);
            Set<String> targetSet = Set.copyOf(targetCarIds);

            // Defensive cleanup in case simulator membership differs from key order
            List<String> extraRemovedIds = new ArrayList<>();
            for (String existingId : workers.keySet()) {
                if (!targetSet.contains(existingId)) {
                    extraRemovedIds.add(existingId);
                }
            }
            for (String removedId : extraRemovedIds) {
                CarAgentWorker worker = workers.remove(removedId);
                if (worker != null) {
                    worker.deactivate();
                }
                ScheduledFuture<?> future = scheduledTasks.remove(removedId);
                if (future != null) {
                    future.cancel(false);
                }
            }
            raceStore.retainOnlyCars(targetSet);

            // Resize core pool if executor is currently running
            if (running && executor != null) {
                executor.setCorePoolSize(newCarCount);
            }

            // Create and schedule workers for newly added cars
            for (String carId : targetCarIds) {
                if (!workers.containsKey(carId)) {
                    CarAgentWorker worker = createWorker(carId);
                    workers.put(carId, worker);
                    if (running && executor != null) {
                        ScheduledFuture<?> future = executor.scheduleWithFixedDelay(
                                worker, 0L, tickIntervalMs, TimeUnit.MILLISECONDS);
                        scheduledTasks.put(carId, future);
                    }
                }
            }

            activeCarCount = newCarCount;
            raceStore.recordEvent(
                    "RACE_CONTROL",
                    "SCENARIO",
                    "Scaled adaptive CarAgentPool to " + activeCarCount + " concurrent cars"
            );
            assert checkRep();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Stops all scheduled worker tasks and shuts down the underlying {@code ExecutorService}
     * cleanly. Calling {@code stop()} when already stopped is a safe no-op.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isRunning() == false} and no background worker tasks remain scheduled.
     */
    public void stop() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            if (!running) {
                return;
            }
            for (ScheduledFuture<?> future : scheduledTasks.values()) {
                future.cancel(false);
            }
            scheduledTasks.clear();

            if (executor != null) {
                executor.shutdown();
                try {
                    if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                        executor.shutdownNow();
                    }
                } catch (InterruptedException ex) {
                    executor.shutdownNow();
                    Thread.currentThread().interrupt();
                }
                executor = null;
            }
            running = false;
            assert checkRep();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Alias for {@link #stop()} supporting try-with-resources cleanup.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isRunning() == false}.
     */
    @Override
    public void close() {
        stop();
    }

    /**
     * Replaces the optional middle-hook {@link StrategyAdvisor} read by all workers.
     *
     * <p><b>Preconditions:</b> None ({@code advisor} may be {@code null} to detach).
     * <p><b>Postconditions:</b> Subsequent event-triggered worker cycles observe {@code advisor}.
     *
     * @param advisor new strategy advisor implementation, or {@code null}
     */
    public void setStrategyAdvisor(StrategyAdvisor advisor) {
        lifecycleLock.lock();
        try {
            assert checkRep();
            this.strategyAdvisor = advisor;
            assert checkRep();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Reports whether the concurrent worker pool is currently running.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} if started and not yet stopped.
     *
     * @return {@code true} if running
     */
    public boolean isRunning() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            return running;
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Returns the current number of active concurrent cars managed by this pool.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is in {@code [MIN_CARS, MAX_CARS]}.
     *
     * @return active car count
     */
    public int getActiveCarCount() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            return activeCarCount;
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Returns an unmodifiable ordered list of active car identifiers managed by this pool.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returned list is unmodifiable and has size {@link #getActiveCarCount()}.
     *
     * @return immutable list of active car IDs
     */
    public List<String> getActiveCarIds() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            List<String> copy = List.copyOf(workers.keySet());
            assert checkRep();
            return copy;
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Returns an immutable diagnostic list describing each active worker's thread binding
     * and completed cycle count for the Pit-Wall UI stream.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returned list is unmodifiable and contains one entry per active car.
     *
     * @return immutable list of active worker thread status strings
     */
    public List<String> getActiveWorkerThreads() {
        lifecycleLock.lock();
        try {
            assert checkRep();
            List<String> labels = new ArrayList<>(workers.size());
            for (CarAgentWorker worker : workers.values()) {
                labels.add(worker.getWorkerStatusLabel());
            }
            List<String> copy = List.copyOf(labels);
            assert checkRep();
            return copy;
        } finally {
            lifecycleLock.unlock();
        }
    }

    private CarAgentWorker createWorker(String carId) {
        return new CarAgentWorker(
                carId,
                simulator,
                ruleEngine,
                pitPlanner,
                raceStore,
                () -> this.strategyAdvisor
        );
    }

    private ScheduledThreadPoolExecutor createExecutor(int poolSize) {
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "turbologic-car-worker-" + threadSequence.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(poolSize, threadFactory);
        pool.setRemoveOnCancelPolicy(true);
        return pool;
    }

    private boolean checkRep() {
        if (activeCarCount < MIN_CARS || activeCarCount > MAX_CARS) {
            return false;
        }
        if (tickIntervalMs < MIN_TICK_INTERVAL_MS) {
            return false;
        }
        if (workers.size() != activeCarCount) {
            return false;
        }
        for (Map.Entry<String, CarAgentWorker> entry : workers.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || !entry.getKey().equals(entry.getValue().getCarId())) {
                return false;
            }
        }
        if (running) {
            return executor != null
                    && !executor.isShutdown()
                    && scheduledTasks.keySet().equals(workers.keySet());
        }
        return scheduledTasks.isEmpty();
    }
}
