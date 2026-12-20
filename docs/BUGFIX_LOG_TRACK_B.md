# TurboLogic — Bug Fix Sprint #2 Log (Track B: Shaheer)

* **Bug ID:** BUG-02 (SE314 Bug Fix Sprint #2)
* **Branch:** `bugfix/worker-thread-sync`
* **Owner:** Shaheer Ahmed Qaiser (Track B)
* **Affected Components:**
  * `src/main/java/com/turbologic/concurrency/CarAgentWorker.java`
  * `src/main/java/com/turbologic/concurrency/CarAgentPool.java`
* **Reproduction & Regression Suite:** `src/test/java/com/turbologic/system/WorkerThreadSyncBugTest.java`

---

## 1. Bug Description

During live dynamic scaling of the concurrent car pool (`CarAgentPool.scaleCarCount(int)`, e.g., scaling down from 8 cars to 2 cars while background `CarAgentWorker` threads are executing), two coupled synchronization defects occurred:

1. **TOCTOU Zombie-Car Publication Race (`CarAgentWorker` vs. `RaceControlStore`):**
   A removed worker thread (e.g., `CAR-04`) that had already passed its `if (!active.get())` guard could be preempted right before publishing to `RaceControlStore`. While paused, the scaling thread called `worker.deactivate()`, cancelled the scheduled task, and called `raceStore.retainOnlyCars(targetSet)` to evict `CAR-04`. When the worker thread resumed, it executed `raceStore.updateCarState(snapshot)` anyway—**resurrecting `CAR-04` as a zombie entry in `RaceControlStore`**.
   * **Observed System Effect:** `CarAgentPool.getActiveCarCount()` reported `2` active workers (`CAR-01`, `CAR-02`), while `RaceControlStore.captureGridFrame(...)` emitted a **torn `GridFrameSnapshot`** containing `3` cars (`CAR-01`, `CAR-02`, plus a frozen zombie `CAR-04` with no active worker thread).
2. **Premature Simulator Eviction Before Worker Deactivation (`CarAgentPool.scaleCarCount`):**
   `CarAgentPool.scaleCarCount(newCarCount)` invoked `simulator.ensureCarCount(newCarCount)` *before* deactivating removed workers, allowing still-active workers on removed cars to hit `IllegalArgumentException("Unknown carId in simulator")` mid-cycle and pollute `RaceControlStore`'s event log with spurious `ERROR` records.

---

## 2. Reproduction Test

Added `WorkerThreadSyncBugTest` in `src/test/java/com/turbologic/system/WorkerThreadSyncBugTest.java` (commit `eabef0e`) with two focused multi-threaded tests executed under Maven Surefire with `<argLine>-ea</argLine>`:

1. **`deactivatedWorkerMustNeverPublishStaleSnapshotAfterRetainOnlyCars()`**
   Wraps `StubRuleEngine` in a `RuleEngine` decorator that signals a `CountDownLatch` right as `evaluate(...)` returns, deterministically landing `worker.deactivate()` + `store.retainOnlyCars(Set.of("CAR-01", "CAR-02"))` inside the post-evaluate TOCTOU window across swept nanosecond offsets.
2. **`rapidPoolScaleDownPreservesGridMembershipAndAvoidsPrematureEvictionErrors()`**
   Runs a live 8-car `CarAgentPool` at the 10 ms minimum tick boundary under realistic ~3 ms rule evaluation latency while repeatedly downscaling `8 -> 2` cars and asserting zero zombie cars in `GridFrameSnapshot` and zero `ERROR` events in `RaceControlStore`.

### Observed Failure Output (Before Fix)

Running `mvn test -Dtest=WorkerThreadSyncBugTest` failed reliably in **0.046 s** on trial 61:

```text
[ERROR] com.turbologic.system.WorkerThreadSyncBugTest.deactivatedWorkerMustNeverPublishStaleSnapshotAfterRetainOnlyCars -- Time elapsed: 0.046 s <<< FAILURE!
org.opentest4j.AssertionFailedError: Runtime assertion or worker error caught on trial 61:
  java.lang.AssertionError: Worker thread sync violation: deactivated worker CAR-04 published stale snapshot to RaceControlStore
```

---

## 3. Runtime Assertion That Caught & Localized the Bug

Placed directly inside `CarAgentWorker.executeSingleCycle()` immediately after `raceStore.updateCarState(snapshot)`:

```java
raceStore.updateTrackStatus(simulator.getTrackStatus());
raceStore.updateCarState(snapshot);
assert active.get() : "Worker thread sync violation: deactivated worker "
        + carId + " published stale snapshot to RaceControlStore";
```

Because `maven-surefire-plugin` runs with `-ea`, this assertion immediately caught the exact line where a deactivated worker violated its postcondition (*"If deactivated prior to completion, skips store mutation and returns `Optional.empty()`"*).

---

## 4. Root Cause Analysis

1. **Check-Then-Act (TOCTOU) Gap:**
   In `CarAgentWorker.executeSingleCycle()`, `active` was only checked via `AtomicBoolean.get()` before Phase 4 (`Act`). Between that check and `raceStore.updateCarState(snapshot)`, the worker acquired `simulator.lock`, constructed `CarStateSnapshot`, queried track status, and acquired `raceStore.lock`. Because `deactivate()` only flipped `active.set(false)` without synchronizing against Phase 4 publication, `retainOnlyCars(targetSet)` could finish *before* the worker's in-flight `updateCarState(snapshot)` acquired `raceStore.lock`.
2. **Unsynchronized Scale-Down Ordering:**
   In `CarAgentPool.scaleCarCount(int)`, `simulator.ensureCarCount(newCarCount)` removed trailing cars from `SilverstoneTelemetrySimulator` *before* their `CarAgentWorker` instances were deactivated and cancelled.

---

## 5. Thread-Safe Fix & Deadlock-Freedom Proof

Implemented in commit `54781b3`:

1. **Atomic Act-Phase Publication Guard (`CarAgentWorker`):**
   * Added a private final `ReentrantLock publicationLock` to `CarAgentWorker`.
   * Kept Phases 1–3 (`Perceive`, `Reason`, `Verify`) **outside** `publicationLock` so slow Gemini API or rule-evaluation work never blocks pool scaling.
   * Wrapped Phase 4 (`if (!active.get())` check, `simulator.applyApprovedActions`, `raceStore.updateTrackStatus`, `raceStore.updateCarState`, `assert active.get()`, and `recordNotableEvents`) inside `publicationLock`.
   * Updated `deactivate()` to acquire `publicationLock`, set `active.set(false)`, and release `publicationLock`. This establishes a strict *happens-before* edge guaranteeing that once `deactivate()` returns, **no in-flight write from that worker can ever touch `simulator` or `raceStore` again**.
2. **Deactivate-Before-Evict Scale-Down Ordering (`CarAgentPool.scaleCarCount`):**
   * When scaling down (`newCarCount < activeCarCount`), `CarAgentPool` now removes and calls `worker.deactivate()` (draining any in-flight Act-phase publication) and cancels each removed worker's `ScheduledFuture` **before** calling `simulator.ensureCarCount(newCarCount)` and `raceStore.retainOnlyCars(targetSet)`.
3. **Deadlock-Freedom Argument (Strict Lock Hierarchy):**
   All locks across the concurrent grid pipeline are acquired strictly in the acyclic partial order:
   `CarAgentPool.lifecycleLock` → `CarAgentWorker.publicationLock` → `{SilverstoneTelemetrySimulator.lock, RaceControlStore.lock}`.
   Neither `SilverstoneTelemetrySimulator` nor `RaceControlStore` ever calls back into `CarAgentWorker` or `CarAgentPool`, so circular wait is impossible.

---

## 6. Verification

Executed full Maven test suite with JVM assertions enabled (`mvn test` with `-ea`):

* `GeminiAiLayerTest`: 5/5 passed
* `PitWallApiTest`: 6/6 passed
* `RaceControlStoreTest`: 4/4 passed
* `RecursivePitPlannerTest`: 10/10 passed
* `SharedContractTest`: 5/5 passed
* `SilverstoneSimAndPoolTest`: 5/5 passed
* `WorkerThreadSyncBugTest`: 2/2 passed (400 TOCTOU trials + 20 rapid `8 -> 2` live pool scale-down rounds)
* **Total:** **37/37 tests passing (`BUILD SUCCESS`)** with zero runtime assertion failures.
