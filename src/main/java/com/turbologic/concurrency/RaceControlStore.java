package com.turbologic.concurrency;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe Phase 2 Abstract Data Type (ADT) maintaining the live multi-car race grid state,
 * global track conditions, toggleable middle-advisor state, and a bounded race-control event log.
 *
 * <p><b>Abstraction Function (AF):</b><br>
 * Represents the live multi-car race grid state, mapping each active {@code carId} in
 * {@code carStates} to its latest immutable {@link CarStateSnapshot} (telemetry snapshot,
 * evaluation report, advisor proposal, radio interpretation, and recursive pit plan), paired
 * with the current {@link TrackStatusSnapshot}, the {@code middleAdvisorEnabled} toggle flag,
 * and a chronological bounded event history ({@code eventHistory}) capped at {@code maxHistorySize}.
 *
 * <p><b>Representation Invariant (RI):</b>
 * <ul>
 *   <li>{@code lock != null}, {@code carStates != null}, {@code eventHistory != null},
 *       and {@code trackStatus != null}.</li>
 *   <li>{@code maxHistorySize >= 1} and {@code nextEventSequence >= 1}.</li>
 *   <li>No null or blank keys and no null values exist in {@code carStates}, and for every entry
 *       {@code (k, v)} in {@code carStates}, {@code k.equals(v.carId())}.</li>
 *   <li>{@code eventHistory.size() <= maxHistorySize}, with no null entries and strictly
 *       increasing {@code sequenceNumber} values.</li>
 * </ul>
 *
 * <p><b>Safety from Rep Exposure:</b><br>
 * All representation fields are {@code private final} (or private primitives/immutable records).
 * All stored snapshot and event types ({@link CarStateSnapshot}, {@link TrackStatusSnapshot},
 * {@link RaceEventRecord}, {@link GridFrameSnapshot}) are immutable records that defensively copy
 * their own maps and lists. Every getter returns unmodifiable defensive copies via
 * {@link Map#copyOf(Map)} or {@link List#copyOf(java.util.Collection)}, so callers can never
 * obtain references to {@code carStates} or {@code eventHistory}.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * All mutable representation state ({@code carStates}, {@code eventHistory}, {@code trackStatus},
 * {@code middleAdvisorEnabled}, and {@code nextEventSequence}) is strictly guarded by the private
 * final {@link ReentrantLock} {@code lock}. Every public read and write acquires {@code lock}
 * before checking the RI ({@code assert checkRep();}) and releases {@code lock} in a {@code finally}
 * block, guaranteeing mutual exclusion, happens-before memory visibility, and atomic multi-field
 * snapshots via {@link #captureGridFrame(List)}.
 */
public final class RaceControlStore {

    /** Default maximum number of race-control events retained in the bounded history log. */
    public static final int DEFAULT_MAX_HISTORY_SIZE = 200;

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, CarStateSnapshot> carStates = new LinkedHashMap<>();
    private final ArrayDeque<RaceEventRecord> eventHistory = new ArrayDeque<>();
    private final int maxHistorySize;

    private TrackStatusSnapshot trackStatus;
    private boolean middleAdvisorEnabled;
    private long nextEventSequence;

    /**
     * Constructs an empty {@code RaceControlStore} with the default event history cap
     * ({@value #DEFAULT_MAX_HISTORY_SIZE}) and default dry green-flag Silverstone track status.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getActiveCarCount() == 0}, {@code getEventHistory().isEmpty()},
     * {@code getMaxHistorySize() == DEFAULT_MAX_HISTORY_SIZE}, and {@code isMiddleAdvisorEnabled() == false}.
     */
    public RaceControlStore() {
        this(DEFAULT_MAX_HISTORY_SIZE);
    }

    /**
     * Constructs an empty {@code RaceControlStore} with a custom bounded event history capacity.
     *
     * <p><b>Preconditions:</b> {@code maxHistorySize >= 1}.
     * <p><b>Postconditions:</b> The store starts empty with {@code getMaxHistorySize() == maxHistorySize},
     * default Silverstone track status, and satisfies its representation invariant.
     *
     * @param maxHistorySize maximum number of recent events retained in memory ({@code >= 1})
     * @throws IllegalArgumentException if {@code maxHistorySize < 1}
     */
    public RaceControlStore(int maxHistorySize) {
        if (maxHistorySize < 1) {
            throw new IllegalArgumentException("maxHistorySize must be >= 1, got: " + maxHistorySize);
        }
        this.maxHistorySize = maxHistorySize;
        this.trackStatus = TrackStatusSnapshot.silverstoneDefault();
        this.middleAdvisorEnabled = false;
        this.nextEventSequence = 1L;
        assert checkRep();
    }

    /**
     * Inserts or replaces the latest immutable state snapshot for {@code snapshot.carId()}.
     *
     * <p><b>Preconditions:</b> {@code snapshot != null}.
     * <p><b>Postconditions:</b> {@code getCarState(snapshot.carId())} equals {@code Optional.of(snapshot)}.
     *
     * @param snapshot latest immutable car state snapshot
     * @throws NullPointerException if {@code snapshot} is null
     */
    public void updateCarState(CarStateSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        lock.lock();
        try {
            assert checkRep();
            carStates.put(snapshot.carId(), snapshot);
            assert checkRep();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the latest immutable state snapshot for {@code carId}, if present.
     *
     * <p><b>Preconditions:</b> {@code carId != null} and not blank.
     * <p><b>Postconditions:</b> Returns {@code Optional.of(snapshot)} if {@code carId} is tracked,
     * or {@link Optional#empty()} otherwise; store state is unchanged.
     *
     * @param carId unique identifier of the car to query
     * @return an {@link Optional} containing the latest immutable {@link CarStateSnapshot}
     * @throws NullPointerException     if {@code carId} is null
     * @throws IllegalArgumentException if {@code carId} is blank
     */
    public Optional<CarStateSnapshot> getCarState(String carId) {
        Objects.requireNonNull(carId, "carId must not be null");
        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }
        lock.lock();
        try {
            assert checkRep();
            Optional<CarStateSnapshot> result = Optional.ofNullable(carStates.get(carId));
            assert checkRep();
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns an immutable defensive copy of all active car states keyed by {@code carId}.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returned map is unmodifiable via {@link Map#copyOf(Map)} and
     * reflects all cars currently tracked in the store.
     *
     * @return unmodifiable map from {@code carId} to its latest {@link CarStateSnapshot}
     */
    public Map<String, CarStateSnapshot> getAllCarStates() {
        lock.lock();
        try {
            assert checkRep();
            Map<String, CarStateSnapshot> copy = Map.copyOf(carStates);
            assert checkRep();
            return copy;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes a car from the live race grid state.
     *
     * <p><b>Preconditions:</b> {@code carId != null} and not blank.
     * <p><b>Postconditions:</b> {@code getCarState(carId)} is empty; returns {@code true}
     * if a snapshot was removed and {@code false} if {@code carId} was not present.
     *
     * @param carId unique identifier of the car to remove
     * @return {@code true} if the car existed and was removed
     * @throws NullPointerException     if {@code carId} is null
     * @throws IllegalArgumentException if {@code carId} is blank
     */
    public boolean removeCar(String carId) {
        Objects.requireNonNull(carId, "carId must not be null");
        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }
        lock.lock();
        try {
            assert checkRep();
            boolean removed = carStates.remove(carId) != null;
            assert checkRep();
            return removed;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Retains only the cars whose IDs appear in {@code activeCarIds}, removing all others.
     * Used when dynamically scaling the active car pool downward.
     *
     * <p><b>Preconditions:</b> {@code activeCarIds != null} and contains no null elements.
     * <p><b>Postconditions:</b> Every remaining key in {@code getAllCarStates()} is a member
     * of {@code activeCarIds}; {@code activeCarIds} is not mutated.
     *
     * @param activeCarIds set of car IDs that should remain active on the grid
     * @throws NullPointerException if {@code activeCarIds} or any element within it is null
     */
    public void retainOnlyCars(Set<String> activeCarIds) {
        Set<String> allowed = Set.copyOf(Objects.requireNonNull(activeCarIds, "activeCarIds must not be null"));
        lock.lock();
        try {
            assert checkRep();
            carStates.keySet().retainAll(allowed);
            assert checkRep();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the number of active cars currently tracked in the store.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is {@code >= 0}.
     *
     * @return count of tracked cars
     */
    public int getActiveCarCount() {
        lock.lock();
        try {
            assert checkRep();
            int size = carStates.size();
            assert checkRep();
            return size;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Appends a new immutable event to the bounded race-control history log, evicting the oldest
     * entry if the log is already at {@code maxHistorySize}.
     *
     * <p><b>Preconditions:</b> {@code carId}, {@code category}, and {@code message} are non-null and non-blank.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>The returned {@link RaceEventRecord} is the newest element of {@link #getEventHistory()}.</li>
     *   <li>{@code getEventHistory().size() <= getMaxHistorySize()}.</li>
     * </ul>
     *
     * @param carId    associated car identifier or {@code "RACE_CONTROL"}
     * @param category structured event category
     * @param message  human-readable event summary
     * @return the immutable {@link RaceEventRecord} appended to history
     * @throws NullPointerException     if any argument is null
     * @throws IllegalArgumentException if any argument is blank
     */
    public RaceEventRecord recordEvent(String carId, String category, String message) {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(message, "message must not be null");
        if (carId.isBlank() || category.isBlank() || message.isBlank()) {
            throw new IllegalArgumentException("carId, category, and message must not be blank");
        }
        lock.lock();
        try {
            assert checkRep();
            RaceEventRecord event = new RaceEventRecord(
                    nextEventSequence++,
                    System.currentTimeMillis(),
                    carId,
                    category,
                    message
            );
            if (eventHistory.size() == maxHistorySize) {
                eventHistory.removeFirst();
            }
            eventHistory.addLast(event);
            assert checkRep();
            return event;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns an unmodifiable chronological copy of the bounded race-control event history.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returned list is unmodifiable via {@link List#copyOf}, has size
     * {@code <= getMaxHistorySize()}, and is ordered from oldest to newest event.
     *
     * @return unmodifiable list of recent {@link RaceEventRecord} entries
     */
    public List<RaceEventRecord> getEventHistory() {
        lock.lock();
        try {
            assert checkRep();
            List<RaceEventRecord> copy = List.copyOf(eventHistory);
            assert checkRep();
            return copy;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the configured maximum number of events retained in history.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is {@code >= 1}.
     *
     * @return maximum event history capacity
     */
    public int getMaxHistorySize() {
        lock.lock();
        try {
            assert checkRep();
            return maxHistorySize;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Replaces the current global track status snapshot.
     *
     * <p><b>Preconditions:</b> {@code newStatus != null}.
     * <p><b>Postconditions:</b> {@code getTrackStatus().equals(newStatus)}.
     *
     * @param newStatus latest immutable {@link TrackStatusSnapshot}
     * @throws NullPointerException if {@code newStatus} is null
     */
    public void updateTrackStatus(TrackStatusSnapshot newStatus) {
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        lock.lock();
        try {
            assert checkRep();
            this.trackStatus = newStatus;
            assert checkRep();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the latest immutable global track status snapshot.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null immutable {@link TrackStatusSnapshot}.
     *
     * @return current track status snapshot
     */
    public TrackStatusSnapshot getTrackStatus() {
        lock.lock();
        try {
            assert checkRep();
            TrackStatusSnapshot status = this.trackStatus;
            assert checkRep();
            return status;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Updates the toggle state controlling whether the optional middle {@code StrategyAdvisor} hook runs.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isMiddleAdvisorEnabled() == enabled}.
     *
     * @param enabled {@code true} to enable the middle strategy advisor hook; {@code false} to bypass it
     */
    public void setMiddleAdvisorEnabled(boolean enabled) {
        lock.lock();
        try {
            assert checkRep();
            this.middleAdvisorEnabled = enabled;
            assert checkRep();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reports whether the optional middle {@code StrategyAdvisor} hook is currently enabled.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the current boolean toggle value without modifying state.
     *
     * @return {@code true} if the middle strategy advisor hook is enabled
     */
    public boolean isMiddleAdvisorEnabled() {
        lock.lock();
        try {
            assert checkRep();
            boolean enabled = this.middleAdvisorEnabled;
            assert checkRep();
            return enabled;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically captures a complete immutable {@link GridFrameSnapshot} of track status,
     * all active cars, recent events, advisor toggle, and worker thread diagnostics under one lock.
     *
     * <p><b>Preconditions:</b> {@code activeWorkerThreads != null} and contains no null elements.
     * <p><b>Postconditions:</b> Returns a completely immutable {@link GridFrameSnapshot} representing
     * a mutually consistent point-in-time view of the grid.
     *
     * @param activeWorkerThreads snapshot of active worker thread descriptions
     * @return an immutable {@link GridFrameSnapshot}
     * @throws NullPointerException if {@code activeWorkerThreads} or any element inside it is null
     */
    public GridFrameSnapshot captureGridFrame(List<String> activeWorkerThreads) {
        List<String> threadCopy = List.copyOf(
                Objects.requireNonNull(activeWorkerThreads, "activeWorkerThreads must not be null"));
        lock.lock();
        try {
            assert checkRep();
            GridFrameSnapshot frame = new GridFrameSnapshot(
                    trackStatus,
                    List.copyOf(carStates.values()),
                    List.copyOf(eventHistory),
                    middleAdvisorEnabled,
                    threadCopy
            );
            assert checkRep();
            return frame;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Verifies the Representation Invariant (RI). Must only be called while holding {@code lock}
     * or during single-threaded construction.
     */
    private boolean checkRep() {
        if (carStates == null || eventHistory == null || trackStatus == null) {
            return false;
        }
        if (maxHistorySize < 1 || nextEventSequence < 1L) {
            return false;
        }
        if (eventHistory.size() > maxHistorySize) {
            return false;
        }
        for (Map.Entry<String, CarStateSnapshot> entry : carStates.entrySet()) {
            String key = entry.getKey();
            CarStateSnapshot value = entry.getValue();
            if (key == null || key.isBlank() || value == null || !key.equals(value.carId())) {
                return false;
            }
        }
        long previousSeq = 0L;
        for (RaceEventRecord event : eventHistory) {
            if (event == null || event.sequenceNumber() <= previousSeq) {
                return false;
            }
            previousSeq = event.sequenceNumber();
        }
        return true;
    }
}
