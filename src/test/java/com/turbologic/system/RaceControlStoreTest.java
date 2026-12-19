package com.turbologic.system;

import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.GridFrameSnapshot;
import com.turbologic.concurrency.RaceControlStore;
import com.turbologic.concurrency.RaceEventRecord;
import com.turbologic.concurrency.TrackStatusSnapshot;
import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioInterpretation;
import com.turbologic.strategy.PitWindowPlan;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SE314 verification suite for the {@link RaceControlStore} Phase 2 ADT and its immutable
 * snapshot DTOs ({@link CarStateSnapshot}, {@link TrackStatusSnapshot}, {@link RaceEventRecord},
 * {@link GridFrameSnapshot}).
 *
 * <p><b>Testing Strategy:</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b> empty store, single/multi-car updates, car removal and
 *       {@code retainOnlyCars}, track status &amp; advisor toggle updates, bounded event history
 *       under capacity vs. overflowing capacity.</li>
 *   <li><b>Boundary Values:</b> {@code maxHistorySize == 1} (minimum valid capacity),
 *       {@code maxHistorySize == 0} and {@code -1} (invalid), {@code trackProgress} at
 *       {@code 0.0, 1.0} and invalid {@code -0.01, 1.01}, physical telemetry bounds
 *       ({@code tire.wear}, {@code tire.pressure_psi}, {@code fuel.kg}, {@code ers.battery_pct}).</li>
 *   <li><b>Rep-Exposure Mutation Attempts:</b> mutating caller-owned {@link HashMap}, {@link ArrayList},
 *       and {@link HashSet} inputs after passing them into {@link CarStateSnapshot} or
 *       {@link RaceControlStore}, and attempting mutation on every returned collection.</li>
 *   <li><b>Multi-Threaded Concurrency Stress Test:</b> 12 concurrent threads (8 writers, 4 readers)
 *       executing thousands of interleaved mutations and atomic {@code captureGridFrame} reads
 *       with JVM {@code -ea} assertions active.</li>
 * </ul>
 */
class RaceControlStoreTest {

    /**
     * Rep-Exposure Mutation Attempt: mutates caller-owned telemetry maps, active-car sets,
     * and worker-thread lists after insertion, and verifies every accessor returns unmodifiable copies.
     */
    @Test
    void storeAndSnapshotsDefensivelyCopyAgainstRepExposure() {
        RaceControlStore store = new RaceControlStore(10);

        Map<String, Object> callerTelemetry = sampleValidTelemetry(35.0, 22.0, 40.0, 65.0);
        CarStateSnapshot snapshot = sampleCarSnapshot("CAR-01", "VER", 5, 0.45, callerTelemetry);

        // Mutate caller's telemetry map after constructing CarStateSnapshot
        callerTelemetry.put("tire.wear", 99.9);
        callerTelemetry.put("INJECTED", "MALICIOUS");
        assertEquals(35.0, snapshot.telemetry().get("tire.wear"));
        assertFalse(snapshot.telemetry().containsKey("INJECTED"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.telemetry().put("tire.wear", 1.0));

        store.updateCarState(snapshot);
        store.recordEvent("CAR-01", "PIT_CALL", "Box this lap for Hards");

        // Mutate returned map/lists from RaceControlStore -> must throw UnsupportedOperationException
        Map<String, CarStateSnapshot> allCars = store.getAllCarStates();
        assertThrows(UnsupportedOperationException.class, () -> allCars.put("CAR-99", snapshot));
        assertThrows(UnsupportedOperationException.class, allCars::clear);

        List<RaceEventRecord> events = store.getEventHistory();
        assertThrows(UnsupportedOperationException.class,
                () -> events.add(new RaceEventRecord(99L, 1L, "CAR-01", "HACK", "Injected")));

        // Mutate caller-owned worker thread list passed into captureGridFrame
        List<String> callerThreads = new ArrayList<>(List.of("CAR-01@worker-1"));
        GridFrameSnapshot frame = store.captureGridFrame(callerThreads);
        callerThreads.clear();

        assertEquals(1, frame.activeWorkerThreads().size());
        assertThrows(UnsupportedOperationException.class, () -> frame.activeWorkerThreads().add("HACK"));
        assertThrows(UnsupportedOperationException.class, () -> frame.cars().add(snapshot));
        assertThrows(UnsupportedOperationException.class,
                () -> frame.recentEvents().add(new RaceEventRecord(100L, 1L, "CAR-01", "HACK", "Injected")));

        // Mutating caller-owned retainOnlyCars set does not corrupt store
        Set<String> keepSet = new HashSet<>(Set.of("CAR-01"));
        store.retainOnlyCars(keepSet);
        keepSet.clear();
        assertEquals(1, store.getActiveCarCount());
    }

    /**
     * Equivalence Partition &amp; Boundary Values: bounded event history FIFO eviction at
     * {@code maxHistorySize == 1} and {@code maxHistorySize == 4}, verifying strictly
     * increasing sequence numbers and capacity enforcement.
     */
    @Test
    void boundedEventHistoryEvictsOldestEntriesAndEnforcesMinCapacityBoundary() {
        // Boundary: maxHistorySize == 1
        RaceControlStore singleSlotStore = new RaceControlStore(1);
        assertEquals(1, singleSlotStore.getMaxHistorySize());
        RaceEventRecord first = singleSlotStore.recordEvent("CAR-01", "RADIO", "First event");
        RaceEventRecord second = singleSlotStore.recordEvent("CAR-01", "RADIO", "Second event");

        assertEquals(1L, first.sequenceNumber());
        assertEquals(2L, second.sequenceNumber());
        assertEquals(List.of(second), singleSlotStore.getEventHistory());

        // Partition: overflowing history retains exact newest maxHistorySize entries in order
        RaceControlStore boundedStore = new RaceControlStore(4);
        for (int i = 1; i <= 12; i++) {
            boundedStore.recordEvent("CAR-01", "EVALUATION", "Event #" + i);
        }
        List<RaceEventRecord> retained = boundedStore.getEventHistory();
        assertEquals(4, retained.size());
        assertEquals(9L, retained.get(0).sequenceNumber());
        assertEquals(12L, retained.get(3).sequenceNumber());
        assertEquals("Event #9", retained.get(0).message());
        assertEquals("Event #12", retained.get(3).message());

        // Invalid capacity boundaries
        assertThrows(IllegalArgumentException.class, () -> new RaceControlStore(0));
        assertThrows(IllegalArgumentException.class, () -> new RaceControlStore(-5));
    }

    /**
     * Equivalence Partitions &amp; Boundary Values: car CRUD lifecycle, track status, advisor toggle,
     * and physical bound validation inside {@link CarStateSnapshot} and {@link TrackStatusSnapshot}.
     */
    @Test
    void enforcesLifecycleOperationsAndPhysicalInvariantBoundaries() {
        RaceControlStore store = new RaceControlStore();
        assertEquals(0, store.getActiveCarCount());
        assertFalse(store.isMiddleAdvisorEnabled());
        assertEquals("Silverstone", store.getTrackStatus().circuit());

        CarStateSnapshot car1 = sampleCarSnapshot(
                "CAR-01", "VER", 1, 0.0, sampleValidTelemetry(0.0, 0.0, 0.0, 0.0));
        CarStateSnapshot car2 = sampleCarSnapshot(
                "CAR-02", "HAM", 12, 1.0, sampleValidTelemetry(100.0, 23.0, 50.0, 100.0));

        store.updateCarState(car1);
        store.updateCarState(car2);
        assertEquals(2, store.getActiveCarCount());
        assertTrue(store.getCarState("CAR-01").isPresent());
        assertTrue(store.getCarState("CAR-99").isEmpty());

        assertTrue(store.removeCar("CAR-01"));
        assertFalse(store.removeCar("CAR-01"));
        assertEquals(1, store.getActiveCarCount());

        TrackStatusSnapshot wetSc = new TrackStatusSnapshot("SC", false, 55.0, true, "Silverstone");
        store.updateTrackStatus(wetSc);
        store.setMiddleAdvisorEnabled(true);
        assertEquals(wetSc, store.getTrackStatus());
        assertTrue(store.isMiddleAdvisorEnabled());

        // Invalid physical telemetry bounds rejected by CarStateSnapshot
        assertThrows(IllegalArgumentException.class, () -> sampleCarSnapshot(
                "CAR-03", "NOR", 1, 0.5, sampleValidTelemetry(100.5, 22.0, 40.0, 50.0)));
        assertThrows(IllegalArgumentException.class, () -> sampleCarSnapshot(
                "CAR-03", "NOR", 1, 0.5, sampleValidTelemetry(20.0, -0.1, 40.0, 50.0)));
        assertThrows(IllegalArgumentException.class, () -> sampleCarSnapshot(
                "CAR-03", "NOR", 1, 0.5, sampleValidTelemetry(20.0, 22.0, -1.0, 50.0)));
        assertThrows(IllegalArgumentException.class, () -> sampleCarSnapshot(
                "CAR-03", "NOR", 1, 0.5, sampleValidTelemetry(20.0, 22.0, 40.0, 105.0)));

        // Invalid TrackStatusSnapshot & CarStateSnapshot domain guards
        assertThrows(IllegalArgumentException.class,
                () -> new TrackStatusSnapshot("BLUE", true, 0.0, false, "Silverstone"));
        assertThrows(IllegalArgumentException.class,
                () -> new TrackStatusSnapshot("GREEN", true, 101.0, false, "Silverstone"));
        assertThrows(IllegalArgumentException.class, () -> sampleCarSnapshot(
                "CAR-03", "NOR", 1, 1.05, sampleValidTelemetry(20.0, 22.0, 40.0, 50.0)));
        assertThrows(IllegalArgumentException.class, () -> store.getCarState("   "));
        assertThrows(NullPointerException.class, () -> store.updateCarState(null));
    }

    /**
     * Multi-Threaded Concurrency Stress Test: 8 writer threads and 4 reader threads concurrently
     * hammer {@link RaceControlStore} with 400 operations each while JVM assertions ({@code -ea})
     * validate {@code checkRep()} at entry and exit of every single call.
     */
    @Test
    void concurrentReadersAndWritersPreserveInvariantsUnderHighContention() throws Exception {
        RaceControlStore store = new RaceControlStore(50);
        int writerThreads = 8;
        int readerThreads = 4;
        int iterationsPerThread = 400;

        CountDownLatch startGate = new CountDownLatch(1);
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(writerThreads + readerThreads);
        List<Future<?>> futures = new ArrayList<>();

        for (int w = 0; w < writerThreads; w++) {
            final int workerIndex = w;
            final String carId = "CAR-0" + (workerIndex + 1);
            futures.add(pool.submit(() -> {
                try {
                    startGate.await();
                    for (int i = 1; i <= iterationsPerThread; i++) {
                        double wear = Math.min(100.0, (i * 0.25) % 100.0);
                        Map<String, Object> telemetry = sampleValidTelemetry(wear, 22.0, 50.0, 60.0);
                        CarStateSnapshot snap = sampleCarSnapshot(
                                carId, "DR" + workerIndex, 1 + (i / 20), (i % 100) / 100.0, telemetry);
                        store.updateCarState(snap);
                        store.recordEvent(carId, "EVALUATION", "Tick " + i);
                        if (i % 40 == 0) {
                            store.updateTrackStatus(new TrackStatusSnapshot(
                                    i % 80 == 0 ? "SC" : "GREEN", true, (i % 50), false, "Silverstone"));
                            store.setMiddleAdvisorEnabled(i % 80 == 0);
                        }
                    }
                } catch (Throwable t) {
                    firstFailure.compareAndSet(null, t);
                }
            }));
        }

        for (int r = 0; r < readerThreads; r++) {
            futures.add(pool.submit(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < iterationsPerThread; i++) {
                        GridFrameSnapshot frame = store.captureGridFrame(List.of("reader-check"));
                        assertTrue(frame.recentEvents().size() <= 50);
                        long prevSeq = 0L;
                        for (RaceEventRecord event : frame.recentEvents()) {
                            assertTrue(event.sequenceNumber() > prevSeq, "Event sequence must stay strictly monotonic");
                            prevSeq = event.sequenceNumber();
                        }
                        Map<String, CarStateSnapshot> cars = store.getAllCarStates();
                        assertTrue(cars.size() <= writerThreads);
                    }
                } catch (Throwable t) {
                    firstFailure.compareAndSet(null, t);
                }
            }));
        }

        startGate.countDown();
        for (Future<?> future : futures) {
            future.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertNull(firstFailure.get(), () -> "Unexpected concurrent failure: " + firstFailure.get());
        assertEquals(writerThreads, store.getActiveCarCount());
        assertEquals(50, store.getEventHistory().size());
    }

    private static Map<String, Object> sampleValidTelemetry(
            double wear, double pressure, double fuelKg, double ersPct) {
        Map<String, Object> map = new HashMap<>();
        map.put("tire.wear", wear);
        map.put("tire.pressure_psi", pressure);
        map.put("fuel.kg", fuelKg);
        map.put("ers.battery_pct", ersPct);
        return map;
    }

    private static CarStateSnapshot sampleCarSnapshot(
            String carId, String driverCode, int lap, double progress, Map<String, Object> telemetry) {
        PitWindowPlan plan = new PitWindowPlan(
                List.of(), 900.0, 40.0, 25.0, false, true, 10, 11, "Stay out");
        return new CarStateSnapshot(
                carId,
                driverCode,
                lap,
                progress,
                false,
                telemetry,
                EvaluationReport.empty(),
                new AdvisorProposal(false, "BYPASSED", "Disabled", "DISABLED", 0L),
                new RadioInterpretation("", "NONE", "FALLBACK", 0L),
                plan,
                1000L
        );
    }
}
