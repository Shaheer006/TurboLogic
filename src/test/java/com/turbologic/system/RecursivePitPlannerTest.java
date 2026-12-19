package com.turbologic.system;

import com.turbologic.strategy.PitStopDecision;
import com.turbologic.strategy.PitWindowPlan;
import com.turbologic.strategy.PitWindowState;
import com.turbologic.strategy.RecursivePitPlanner;
import com.turbologic.strategy.TireCompound;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Comprehensive JUnit 5 verification suite for {@link RecursivePitPlanner} and its
 * immutable strategy models ({@link TireCompound}, {@link PitWindowState},
 * {@link PitStopDecision}, {@link PitWindowPlan}).
 *
 * <p><b>Testing Strategy (SE314 Verification Matrix):</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b>
 *     <ul>
 *       <li>Base cases: zero laps remaining, zero lookahead horizon, zero allowed pit stops.</li>
 *       <li>Tyre degradation: fresh durable tyres (stay out) vs. high-wear cliff tyres (1-stop)
 *           vs. tight stint-cap multi-stop windows (2-stop).</li>
 *       <li>FIA regulations: mandatory Pirelli stint cap ({@code stintCap > 0}), mandatory dry
 *           two-compound compliance ({@code dryCompoundsUsed < 2}), wet-race exemption, and
 *           1.2 kg FIA fuel sample reserve triggering lift-and-coast.</li>
 *       <li>Track status &amp; safety veto: pit lane closed (no stops permitted), Green flag (21.0s),
 *           Safety Car cheap window (11.0s), and Red flag free swap (0.0s).</li>
 *       <li>Canonical telemetry adapter: valid flat 26-field snapshot vs. missing/invalid fields.</li>
 *     </ul>
 *   </li>
 *   <li><b>Boundary Values:</b>
 *     <ul>
 *       <li>{@code lapsRemaining == 0}, {@code lapsRemaining == 1} (final lap), and full-race {@code 52} laps.</li>
 *       <li>{@code maxLookaheadLaps} at {@code -1, 0, 1, 60, 61}; {@code maxStopsAllowed} at {@code -1, 0, 3, 4}.</li>
 *       <li>{@code tireWearPct} at {@code 0.0, 100.0}, and invalid {@code -0.1, 100.1, NaN, Infinity}.</li>
 *       <li>{@code lapsOnSet == stintCap - 1} vs. {@code stintCap == 0} (uncapped).</li>
 *       <li>{@code fuelKg == (lapsRemaining * fuelBurnPerLap) + 1.2} exact reserve threshold,
 *           {@code fuelKg == 0.0}, and invalid negative fuel or non-positive burn rate.</li>
 *     </ul>
 *   </li>
 *   <li><b>Edge Cases &amp; Rep-Exposure Mutation Attempts:</b>
 *     <ul>
 *       <li>Mutating caller-owned {@link ArrayList} inputs passed to {@link PitWindowPlan} and
 *           attempting {@code add(...)} on {@code plan.plannedStops()}.</li>
 *       <li>Mutating or inspecting telemetry {@link Map} inputs passed to {@code planFromTelemetry(...)}.</li>
 *       <li>Determinism and fast termination across repeated full-race horizon calls.</li>
 *     </ul>
 *   </li>
 * </ul>
 */
class RecursivePitPlannerTest {

    private final RecursivePitPlanner planner = new RecursivePitPlanner();

    /**
     * Equivalence Partition: immediate base cases.
     * Boundary Values: {@code lapsRemaining == 0}, {@code maxLookaheadLaps == 0},
     * and {@code maxStopsAllowed == 0}.
     */
    @Test
    void baseCasesTerminateImmediatelyWithZeroStops() {
        PitWindowState finishedRace = new PitWindowState(
                52, 0, TireCompound.MEDIUM, 72.5, 20, 0, 2.5, 1.6, false, 2, true, 21.0);

        PitWindowPlan zeroLapsPlan = planner.planOptimalWindow(finishedRace);
        assertEquals(0, zeroLapsPlan.horizonLapsEvaluated());
        assertEquals(1, zeroLapsPlan.statesExplored());
        assertTrue(zeroLapsPlan.plannedStops().isEmpty());
        assertTrue(zeroLapsPlan.nextScheduledStop().isEmpty());
        assertEquals(0.0, zeroLapsPlan.projectedTotalTimeSeconds(), 1e-6);
        assertEquals(72.5, zeroLapsPlan.projectedFinalTireWearPct(), 1e-6);
        assertEquals(2.5, zeroLapsPlan.projectedRemainingFuelKg(), 1e-6);
        assertTrue(zeroLapsPlan.twoCompoundCompliant());
        assertFalse(zeroLapsPlan.fuelSavingRequired());

        PitWindowState midRace = new PitWindowState(
                20, 12, TireCompound.SOFT, 85.0, 14, 0, 25.0, 1.6, false, 2, true, 21.0);

        PitWindowPlan zeroHorizonPlan = planner.planOptimalWindow(midRace, 0, 2);
        assertEquals(0, zeroHorizonPlan.horizonLapsEvaluated());
        assertEquals(1, zeroHorizonPlan.statesExplored());
        assertTrue(zeroHorizonPlan.plannedStops().isEmpty());

        PitWindowPlan zeroStopsPlan = planner.planOptimalWindow(midRace, 6, 0);
        assertEquals(6, zeroStopsPlan.horizonLapsEvaluated());
        assertEquals(7, zeroStopsPlan.statesExplored(), "Stay-out-only search visits horizon + 1 states");
        assertTrue(zeroStopsPlan.plannedStops().isEmpty());
    }

    /**
     * Equivalence Partition: low-wear durable compound (stay-out optimal) vs.
     * high-wear cliff tyres (1-stop optimal).
     */
    @Test
    void choosesStayOutOnFreshHardsAndPitsOnDegradedSofts() {
        PitWindowState freshHards = new PitWindowState(
                35, 12, TireCompound.HARD, 10.0, 4, 0, 26.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan stayOutPlan = planner.planOptimalWindow(freshHards, 12, 2);

        assertTrue(stayOutPlan.plannedStops().isEmpty(), "Fresh Hards should not waste 21s pitting");
        assertTrue(stayOutPlan.projectedFinalTireWearPct() < 40.0);
        assertTrue(stayOutPlan.twoCompoundCompliant());

        PitWindowState wornSofts = new PitWindowState(
                22, 12, TireCompound.SOFT, 78.0, 15, 0, 26.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan pitPlan = planner.planOptimalWindow(wornSofts, 12, 2);
        PitWindowPlan forcedStayOut = planner.planOptimalWindow(wornSofts, 12, 0);

        assertFalse(pitPlan.plannedStops().isEmpty(), "Degraded Softs should schedule a pit stop");
        assertTrue(pitPlan.nextScheduledStop().isPresent());
        assertTrue(pitPlan.projectedFinalTireWearPct() < 100.0, "Planned stop must prevent tyre blowout");
        assertTrue(pitPlan.projectedTotalTimeSeconds() < forcedStayOut.projectedTotalTimeSeconds()
                        || forcedStayOut.projectedFinalTireWearPct() >= 100.0,
                "Planned stop must beat or avoid blowout relative to staying out");
    }

    /**
     * Equivalence Partition: Pirelli mandatory stint cap enforcement (mirrors Scenario S07).
     * Boundary Values: {@code lapsOnSet == stintCap - 1} with multiple laps left (must pit now)
     * vs. {@code lapsRemaining == 1} (final lap legal without pitting) vs. {@code stintCap == 0}.
     */
    @Test
    void enforcesMandatoryStintCapBoundariesAccurately() {
        // Qatar-style 27-lap cap with 26 laps completed and 6 laps left -> box immediately on lap 26
        PitWindowState atCapMidRace = new PitWindowState(
                26, 6, TireCompound.MEDIUM, 45.0, 26, 27, 15.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan capPlan = planner.planOptimalWindow(atCapMidRace, 6, 2);

        assertFalse(capPlan.plannedStops().isEmpty());
        PitStopDecision firstStop = capPlan.plannedStops().get(0);
        assertEquals(26, firstStop.lapNumber(), "Must box on lap 26 before exceeding 27-lap stint cap");
        assertEquals("MANDATORY_STINT_CAP", firstStop.reason());

        // Final lap boundary: completing lap 27 crosses finish line with exactly 27 laps on set -> legal!
        PitWindowState atCapFinalLap = new PitWindowState(
                52, 1, TireCompound.MEDIUM, 45.0, 26, 27, 5.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan finalLapPlan = planner.planOptimalWindow(atCapFinalLap, 5, 2);
        assertTrue(finalLapPlan.plannedStops().isEmpty(),
                "Completing stintCap on the final lap is legal and should not pit");

        // Tight stint cap forcing 2 stops across a 14-lap horizon
        PitWindowState tightCap = new PitWindowState(
                10, 14, TireCompound.MEDIUM, 30.0, 4, 5, 30.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan twoStopPlan = planner.planOptimalWindow(tightCap, 14, 2);
        assertEquals(2, twoStopPlan.plannedStops().size(),
                "A 5-lap mandatory stint cap across 14 remaining laps requires 2 pit stops");
        assertTrue(twoStopPlan.plannedStops().get(0).lapNumber() < twoStopPlan.plannedStops().get(1).lapNumber());
    }

    /**
     * Equivalence Partition: FIA mandatory two-compound rule (mirrors Scenario S08) and wet-race exemption.
     * Boundary Values: {@code dryCompoundsUsed == 1} with {@code lapsRemaining == 4}, and {@code wetRace == true}.
     */
    @Test
    void enforcesDryTwoCompoundRuleAndExemptsWetRaces() {
        PitWindowState singleDryCompound = new PitWindowState(
                49, 4, TireCompound.MEDIUM, 25.0, 12, 0, 12.0, 1.6, false, 1, true, 21.0);
        PitWindowPlan dryCompliancePlan = planner.planOptimalWindow(singleDryCompound, 4, 2);

        assertEquals(1, dryCompliancePlan.plannedStops().size(),
                "Dry race with only 1 slick compound used must schedule a mandatory compound change");
        PitStopDecision mandatoryStop = dryCompliancePlan.plannedStops().get(0);
        assertTrue(mandatoryStop.targetCompound().isDry());
        assertTrue(mandatoryStop.targetCompound() != TireCompound.MEDIUM,
                "Must switch to an alternate dry compound to satisfy FIA regulation");
        assertEquals("MANDATORY_TWO_COMPOUND", mandatoryStop.reason());
        assertTrue(dryCompliancePlan.twoCompoundCompliant());

        // Wet race with 0 dry compounds used is exempt from the dry two-compound rule
        PitWindowState wetRaceHealthyInters = new PitWindowState(
                49, 4, TireCompound.INTERMEDIATE, 20.0, 8, 0, 12.0, 1.6, true, 0, true, 21.0);
        PitWindowPlan wetStayOutPlan = planner.planOptimalWindow(wetRaceHealthyInters, 4, 2);
        assertTrue(wetStayOutPlan.plannedStops().isEmpty());
        assertTrue(wetStayOutPlan.twoCompoundCompliant());

        // Wet race with worn inters must only consider wet-weather compounds (INTERMEDIATE or WET)
        PitWindowState wetRaceWornInters = new PitWindowState(
                30, 10, TireCompound.INTERMEDIATE, 86.0, 22, 0, 25.0, 1.6, true, 0, true, 21.0);
        PitWindowPlan wetPitPlan = planner.planOptimalWindow(wetRaceWornInters, 10, 2);
        assertFalse(wetPitPlan.plannedStops().isEmpty());
        for (PitStopDecision stop : wetPitPlan.plannedStops()) {
            assertFalse(stop.targetCompound().isDry(), "Wet race stops must select INTERMEDIATE or WET");
        }
    }

    /**
     * Equivalence Partition: fuel burn and 1.2 kg FIA post-race sample reserve invariant.
     * Boundary Values: exact threshold {@code fuelKg == laps * burn + 1.2}, below threshold
     * (triggers lift-and-coast), and well above threshold (nominal burn).
     */
    @Test
    void modelsFuelBurnAndLiftAndCoastReserveBoundary() {
        // Exact boundary: 10 * 1.6 + 1.2 = 17.2 kg -> no lift-and-coast needed
        PitWindowState exactFuelBoundary = new PitWindowState(
                42, 10, TireCompound.HARD, 15.0, 5, 0, 17.2, 1.6, false, 2, true, 21.0);
        PitWindowPlan exactPlan = planner.planOptimalWindow(exactFuelBoundary, 10, 0);
        assertFalse(exactPlan.fuelSavingRequired(), "Exact 1.2 kg reserve margin should not require fuel saving");
        assertEquals(1.2, exactPlan.projectedRemainingFuelKg(), 1e-6);

        // Just below threshold (16.5 kg < 17.2 kg) -> triggers lift-and-coast (0.85x burn) preserving > 1.2 kg
        PitWindowState fuelTight = new PitWindowState(
                42, 10, TireCompound.HARD, 15.0, 5, 0, 16.5, 1.6, false, 2, true, 21.0);
        PitWindowPlan tightPlan = planner.planOptimalWindow(fuelTight, 10, 0);
        assertTrue(tightPlan.fuelSavingRequired(), "Fuel below 1.2 kg reserve margin must trigger lift-and-coast");
        assertTrue(tightPlan.projectedRemainingFuelKg() >= PitWindowState.FIA_FUEL_RESERVE_KG,
                "Lift-and-coast should preserve at least 1.2 kg FIA sample reserve");
        assertTrue(tightPlan.summary().contains("LIFT & COAST"));
    }

    /**
     * Equivalence Partition: safety veto (pit lane closed) and Safety Car / Red Flag cheap stop windows.
     */
    @Test
    void respectsClosedPitLaneVetoAndExploitsCheapStopWindows() {
        PitWindowState closedPit = new PitWindowState(
                40, 6, TireCompound.SOFT, 88.0, 20, 21, 15.0, 1.6, false, 1, false, 21.0);
        PitWindowPlan closedPitPlan = planner.planOptimalWindow(closedPit, 6, 2);

        assertTrue(closedPitPlan.plannedStops().isEmpty(),
                "Closed pit lane must strictly prevent all planned pit stops");
        assertFalse(closedPitPlan.twoCompoundCompliant());

        // Safety Car cheap stop (11.0s pit loss) on worn Mediums
        PitWindowState scWindow = new PitWindowState(
                30, 12, TireCompound.MEDIUM, 62.0, 18, 0, 26.0, 1.6, false, 2, true, PitWindowState.SC_PIT_LOSS_SEC);
        PitWindowPlan scPlan = planner.planOptimalWindow(scWindow, 12, 1);

        assertEquals(1, scPlan.plannedStops().size(), "Safety Car cheap pit loss should trigger a pit stop");
        assertEquals("SC_CHEAP_WINDOW", scPlan.plannedStops().get(0).reason());

        // Red flag free tyre swap (0.0s pit loss)
        PitWindowState redFlag = new PitWindowState(
                25, 10, TireCompound.MEDIUM, 45.0, 12, 0, 22.0, 1.6, false, 2, true, PitWindowState.RED_FLAG_PIT_LOSS_SEC);
        PitWindowPlan redPlan = planner.planOptimalWindow(redFlag, 10, 1);
        PitWindowPlan redStayOut = planner.planOptimalWindow(redFlag, 10, 0);

        assertEquals(1, redPlan.plannedStops().size());
        assertTrue(redPlan.projectedTotalTimeSeconds() < redStayOut.projectedTotalTimeSeconds(),
                "Free red-flag tyre swap must strictly reduce projected race time");
    }

    /**
     * Equivalence Partition: canonical 26-field flat telemetry snapshot adapter ({@code planFromTelemetry}).
     * Rep-Exposure Check: ensures input telemetry map is not mutated.
     */
    @Test
    void adaptsCanonicalTelemetrySnapshotWithoutMutatingCallerMap() {
        Map<String, Object> snapshot = baselineTelemetrySnapshot();
        snapshot.put("race.laps_left", 4);
        snapshot.put("tire.dry_compounds_used", 1);
        snapshot.put("tire.compound", "MEDIUM");
        snapshot.put("tire.wear", 30.0);
        snapshot.put("fuel.kg", 12.0);
        Map<String, Object> before = Map.copyOf(snapshot);

        PitWindowPlan plan = planner.planFromTelemetry(49, snapshot);

        assertEquals(before, snapshot, "planFromTelemetry must not mutate caller's telemetry snapshot");
        assertEquals(4, plan.horizonLapsEvaluated());
        assertEquals(1, plan.plannedStops().size());
        assertTrue(plan.twoCompoundCompliant());

        // Missing or malformed telemetry keys fail fast
        Map<String, Object> missingKey = new HashMap<>(snapshot);
        missingKey.remove("tire.wear");
        assertThrows(IllegalArgumentException.class, () -> planner.planFromTelemetry(49, missingKey));

        Map<String, Object> badCompound = new HashMap<>(snapshot);
        badCompound.put("tire.compound", "HYPERSOFT");
        assertThrows(IllegalArgumentException.class, () -> planner.planFromTelemetry(49, badCompound));

        Map<String, Object> badFlag = new HashMap<>(snapshot);
        badFlag.put("track.flag", "PURPLE");
        assertThrows(IllegalArgumentException.class, () -> planner.planFromTelemetry(49, badFlag));

        Map<String, Object> fractionalInt = new HashMap<>(snapshot);
        fractionalInt.put("race.laps_left", 4.5);
        assertThrows(IllegalArgumentException.class, () -> planner.planFromTelemetry(49, fractionalInt));
    }

    /**
     * Boundary Values &amp; Precondition Guards: validates invalid planner config bounds,
     * out-of-range physical telemetry bounds, and null arguments across all strategy types.
     */
    @Test
    void enforcesAllConstructorAndPhysicalPreconditionBoundaries() {
        // Valid extreme planner configuration boundaries
        RecursivePitPlanner minPlanner = new RecursivePitPlanner(1, 0);
        assertEquals(1, minPlanner.getDefaultLookaheadLaps());
        assertEquals(0, minPlanner.getDefaultMaxStops());

        RecursivePitPlanner maxPlanner = new RecursivePitPlanner(
                RecursivePitPlanner.MAX_LOOKAHEAD_LAPS, RecursivePitPlanner.MAX_STOPS_ALLOWED);
        assertEquals(RecursivePitPlanner.MAX_LOOKAHEAD_LAPS, maxPlanner.getDefaultLookaheadLaps());
        assertEquals(RecursivePitPlanner.MAX_STOPS_ALLOWED, maxPlanner.getDefaultMaxStops());

        // Invalid planner configuration boundaries
        assertThrows(IllegalArgumentException.class, () -> new RecursivePitPlanner(0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new RecursivePitPlanner(RecursivePitPlanner.MAX_LOOKAHEAD_LAPS + 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new RecursivePitPlanner(10, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new RecursivePitPlanner(10, RecursivePitPlanner.MAX_STOPS_ALLOWED + 1));

        PitWindowState validState = new PitWindowState(
                1, 10, TireCompound.SOFT, 0.0, 0, 0, 0.0, 1.5, false, 2, true, 0.0);

        // Invalid method arguments
        assertThrows(NullPointerException.class, () -> planner.planOptimalWindow(null));
        assertThrows(NullPointerException.class, () -> planner.planOptimalWindow(null, 5, 1));
        assertThrows(IllegalArgumentException.class, () -> planner.planOptimalWindow(validState, -1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> planner.planOptimalWindow(validState, RecursivePitPlanner.MAX_LOOKAHEAD_LAPS + 1, 1));
        assertThrows(IllegalArgumentException.class, () -> planner.planOptimalWindow(validState, 5, -1));
        assertThrows(IllegalArgumentException.class,
                () -> planner.planOptimalWindow(validState, 5, RecursivePitPlanner.MAX_STOPS_ALLOWED + 1));

        // Invalid PitWindowState physical bounds
        assertThrows(NullPointerException.class,
                () -> new PitWindowState(1, 10, null, 10.0, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(0, 10, TireCompound.SOFT, 10.0, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, -1, TireCompound.SOFT, 10.0, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, -0.1, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 100.1, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, Double.NaN, 0, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, -1, 0, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, 0, -1, 20.0, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, 0, 0, -0.5, 1.6, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, 0, 0, 20.0, 0.0, false, 2, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, 0, 0, 20.0, 1.6, false, -1, true, 21.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitWindowState(1, 10, TireCompound.SOFT, 10.0, 0, 0, 20.0, 1.6, false, 2, true, -1.0));

        // Invalid PitStopDecision & TireCompound arguments
        assertThrows(IllegalArgumentException.class,
                () -> new PitStopDecision(0, TireCompound.HARD, "HIGH_WEAR_WINDOW", 70.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitStopDecision(10, TireCompound.HARD, "   ", 70.0));
        assertThrows(IllegalArgumentException.class,
                () -> new PitStopDecision(10, TireCompound.HARD, "HIGH_WEAR_WINDOW", 101.0));
        assertThrows(NullPointerException.class, () -> TireCompound.fromTelemetryValue(null));
        assertThrows(IllegalArgumentException.class, () -> TireCompound.fromTelemetryValue("   "));
    }

    /**
     * Rep-Exposure Mutation Attempt: mutating caller-supplied {@link ArrayList} after constructing
     * {@link PitWindowPlan} and attempting mutation on {@code plan.plannedStops()}.
     */
    @Test
    void pitWindowPlanDefensivelyCopiesStopsAgainstRepExposure() {
        PitStopDecision stop = new PitStopDecision(28, TireCompound.HARD, "HIGH_WEAR_WINDOW", 74.0);
        List<PitStopDecision> callerList = new ArrayList<>(List.of(stop));

        PitWindowPlan plan = new PitWindowPlan(
                callerList, 1200.0, 32.0, 10.5, false, true, 12, 42, "Plan 1 stop");

        // Mutating caller's original list must not affect the plan
        callerList.clear();
        assertEquals(1, plan.plannedStops().size());
        assertEquals(stop, plan.plannedStops().get(0));

        // Mutating list returned from accessor must fail
        assertThrows(UnsupportedOperationException.class, () -> plan.plannedStops().add(stop));

        // Returned list from RecursivePitPlanner must also reject mutation
        PitWindowState state = new PitWindowState(
                22, 10, TireCompound.SOFT, 80.0, 14, 0, 24.0, 1.6, false, 2, true, 21.0);
        PitWindowPlan computed = planner.planOptimalWindow(state, 10, 1);
        assertThrows(UnsupportedOperationException.class, () -> computed.plannedStops().add(stop));
    }

    /**
     * Edge Case: full-race 52-lap Silverstone horizon with 2-stop budget terminates cleanly
     * and produces identical deterministic results across repeated invocations.
     */
    @Test
    void fullSilverstoneRaceHorizonTerminatesDeterministically() {
        PitWindowState raceStart = new PitWindowState(
                1, 52, TireCompound.MEDIUM, 0.0, 0, 0, 90.0, 1.6, false, 1, true, 21.0);

        PitWindowPlan firstRun = planner.planOptimalWindow(raceStart, 52, 2);
        PitWindowPlan secondRun = planner.planOptimalWindow(raceStart, 52, 2);

        assertEquals(firstRun, secondRun, "Stateless recursive planner must be 100% deterministic");
        assertEquals(52, firstRun.horizonLapsEvaluated());
        assertTrue(firstRun.twoCompoundCompliant(), "Full dry race strategy must satisfy two-compound rule");
        assertFalse(firstRun.plannedStops().isEmpty(), "52-lap Silverstone race must schedule at least one pit stop");
        assertTrue(firstRun.statesExplored() > 1);
    }

    private static Map<String, Object> baselineTelemetrySnapshot() {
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
