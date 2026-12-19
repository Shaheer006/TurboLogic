package com.turbologic.concurrency;

import java.util.List;
import java.util.Objects;

/**
 * Immutable point-in-time frame of the entire live multi-car race grid captured atomically
 * from {@link RaceControlStore} for streaming to the Pit-Wall UI and concurrent readers.
 *
 * <p><b>Preconditions:</b> {@code trackStatus}, {@code cars}, {@code recentEvents}, and
 * {@code activeWorkerThreads} (plus every element inside those lists) must be non-null.
 * <p><b>Postconditions:</b> All list components are defensively copied via {@link List#copyOf},
 * preventing any representation exposure.
 *
 * @param trackStatus          current Silverstone track and flag status
 * @param cars                 ordered immutable list of active car state snapshots
 * @param recentEvents         chronological bounded list of recent race-control events
 * @param middleAdvisorEnabled {@code true} if the optional middle {@code StrategyAdvisor} hook is enabled
 * @param activeWorkerThreads  snapshot of active car-worker thread names and states
 */
public record GridFrameSnapshot(
        TrackStatusSnapshot trackStatus,
        List<CarStateSnapshot> cars,
        List<RaceEventRecord> recentEvents,
        boolean middleAdvisorEnabled,
        List<String> activeWorkerThreads
) {
    /**
     * Compact constructor enforcing non-null references and defensive copying of all lists.
     *
     * <p><b>Preconditions:</b> All parameters and all list elements are non-null.
     * <p><b>Postconditions:</b> {@code cars}, {@code recentEvents}, and {@code activeWorkerThreads}
     * are unmodifiable defensive copies.
     *
     * @throws NullPointerException if any parameter or any element inside a list is null
     */
    public GridFrameSnapshot {
        Objects.requireNonNull(trackStatus, "trackStatus must not be null");
        cars = List.copyOf(Objects.requireNonNull(cars, "cars must not be null"));
        recentEvents = List.copyOf(Objects.requireNonNull(recentEvents, "recentEvents must not be null"));
        activeWorkerThreads = List.copyOf(
                Objects.requireNonNull(activeWorkerThreads, "activeWorkerThreads must not be null"));
    }
}
