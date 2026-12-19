package com.turbologic.strategy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic recursive F1 pit-window planner that explores multi-lap stint strategies
 * across tyre wear degradation, Pirelli mandatory stint caps, FIA fuel sample reserves,
 * and dry-race two-compound regulations.
 *
 * <p><b>Abstraction Function (AF):</b><br>
 * Represents a configured, stateless recursive strategy solver with default lookahead horizon
 * {@code defaultLookaheadLaps} and default pit-stop budget {@code defaultMaxStops}. Given any
 * immutable {@link PitWindowState}, it evaluates feasible stay-out and compound-change trajectories
 * and selects the minimum-cost compliant {@link PitWindowPlan}.
 *
 * <p><b>Representation Invariant (RI):</b>
 * <ul>
 *   <li>{@code 1 <= defaultLookaheadLaps <= MAX_LOOKAHEAD_LAPS}</li>
 *   <li>{@code 0 <= defaultMaxStops <= MAX_STOPS_ALLOWED}</li>
 * </ul>
 *
 * <p><b>Safety from Rep Exposure:</b><br>
 * All fields are {@code private final} primitive integers. Every returned {@link PitWindowPlan}
 * and {@link PitStopDecision} is an immutable record with defensively copied collections, and
 * no internal mutable search state is ever retained or exposed.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * Instances of {@code RecursivePitPlanner} are completely immutable after construction. Each call
 * to {@link #planOptimalWindow} allocates its own stack-confined {@code SearchContext} and
 * backtracking stop list, so concurrent {@code CarAgentWorker} threads may share a single planner
 * instance safely without synchronization.
 */
public final class RecursivePitPlanner {

    /** Default multi-lap lookahead horizon when callers omit an explicit horizon. */
    public static final int DEFAULT_LOOKAHEAD_LAPS = 15;

    /** Default maximum number of pit stops explored within one lookahead horizon. */
    public static final int DEFAULT_MAX_STOPS = 2;

    /** Hard upper bound on lookahead horizon length to preserve bounded search cost. */
    public static final int MAX_LOOKAHEAD_LAPS = 60;

    /** Hard upper bound on planned pit stops per horizon search. */
    public static final int MAX_STOPS_ALLOWED = 3;

    // --- Silverstone 2026 baseline lap-time, fuel, tyre, and FIA penalty constants ---
    private static final double BASE_LAP_TIME_SEC = 89.5;
    private static final double FUEL_WEIGHT_PENALTY_PER_KG = 0.032;
    private static final double LIFT_AND_COAST_BURN_FACTOR = 0.85;
    private static final double LIFT_AND_COAST_TIME_PENALTY_SEC = 0.45;
    private static final double WEAR_CLIFF_THRESHOLD_PCT = 80.0;
    private static final double WEAR_CLIFF_EXTRA_PENALTY_PER_PCT = 0.14;
    private static final double BLOWOUT_WEAR_PENALTY_SEC = 120.0;
    private static final double STINT_CAP_VIOLATION_PENALTY_SEC = 300.0;
    private static final double TWO_COMPOUND_VIOLATION_PENALTY_SEC = 300.0;
    private static final double FUEL_RESERVE_VIOLATION_PENALTY_SEC = 600.0;
    private static final double TIE_EPSILON = 1e-9;

    private static final List<TireCompound> DRY_CANDIDATES =
            List.of(TireCompound.SOFT, TireCompound.MEDIUM, TireCompound.HARD);
    private static final List<TireCompound> WET_CANDIDATES =
            List.of(TireCompound.INTERMEDIATE, TireCompound.WET);

    private final int defaultLookaheadLaps;
    private final int defaultMaxStops;

    /**
     * Creates a {@code RecursivePitPlanner} using the default lookahead horizon
     * ({@value #DEFAULT_LOOKAHEAD_LAPS} laps) and default pit-stop budget
     * ({@value #DEFAULT_MAX_STOPS} stops).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getDefaultLookaheadLaps() == DEFAULT_LOOKAHEAD_LAPS}
     * and {@code getDefaultMaxStops() == DEFAULT_MAX_STOPS}.
     */
    public RecursivePitPlanner() {
        this(DEFAULT_LOOKAHEAD_LAPS, DEFAULT_MAX_STOPS);
    }

    /**
     * Creates a {@code RecursivePitPlanner} with custom default lookahead and stop bounds.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code 1 <= defaultLookaheadLaps <= MAX_LOOKAHEAD_LAPS}.</li>
     *   <li>{@code 0 <= defaultMaxStops <= MAX_STOPS_ALLOWED}.</li>
     * </ul>
     * <p><b>Postconditions:</b> The planner stores the validated defaults and satisfies its RI.
     *
     * @param defaultLookaheadLaps default number of future laps to explore
     * @param defaultMaxStops      default maximum pit stops allowed within a lookahead plan
     * @throws IllegalArgumentException if either parameter falls outside its valid bounds
     */
    public RecursivePitPlanner(int defaultLookaheadLaps, int defaultMaxStops) {
        if (defaultLookaheadLaps < 1 || defaultLookaheadLaps > MAX_LOOKAHEAD_LAPS) {
            throw new IllegalArgumentException(
                    "defaultLookaheadLaps must be in [1, " + MAX_LOOKAHEAD_LAPS + "], got: " + defaultLookaheadLaps);
        }
        if (defaultMaxStops < 0 || defaultMaxStops > MAX_STOPS_ALLOWED) {
            throw new IllegalArgumentException(
                    "defaultMaxStops must be in [0, " + MAX_STOPS_ALLOWED + "], got: " + defaultMaxStops);
        }
        this.defaultLookaheadLaps = defaultLookaheadLaps;
        this.defaultMaxStops = defaultMaxStops;
        assert checkRep();
    }

    /**
     * Returns this planner's configured default lookahead horizon in laps.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is in {@code [1, MAX_LOOKAHEAD_LAPS]}.
     *
     * @return default lookahead horizon in laps
     */
    public int getDefaultLookaheadLaps() {
        assert checkRep();
        return defaultLookaheadLaps;
    }

    /**
     * Returns this planner's configured default maximum pit-stop budget.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is in {@code [0, MAX_STOPS_ALLOWED]}.
     *
     * @return default maximum number of pit stops explored
     */
    public int getDefaultMaxStops() {
        assert checkRep();
        return defaultMaxStops;
    }

    /**
     * Recursively computes the optimal pit-window plan from {@code initialState} using this
     * planner's configured default lookahead horizon and stop budget.
     *
     * <p><b>Preconditions:</b> {@code initialState != null}.
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link PitWindowPlan} evaluating
     *       {@code Math.min(initialState.lapsRemaining(), getDefaultLookaheadLaps())} laps.</li>
     *   <li>Every planned stop respects {@code initialState.pitLaneOpen()} and has a lap number
     *       within the evaluated horizon.</li>
     * </ul>
     *
     * @param initialState immutable starting vehicle and race state
     * @return optimal immutable {@link PitWindowPlan}
     * @throws NullPointerException if {@code initialState} is null
     */
    public PitWindowPlan planOptimalWindow(PitWindowState initialState) {
        assert checkRep();
        Objects.requireNonNull(initialState, "initialState must not be null");
        PitWindowPlan plan = planOptimalWindow(initialState, defaultLookaheadLaps, defaultMaxStops);
        assert checkRep();
        return plan;
    }

    /**
     * Convenience entry point that extracts a {@link PitWindowState} from a canonical flat
     * dotted telemetry snapshot and computes the optimal pit-window plan using default bounds.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code currentLap >= 1}.</li>
     *   <li>{@code telemetrySnapshot} is non-null and satisfies
     *       {@link PitWindowState#fromTelemetrySnapshot(int, Map)}.</li>
     * </ul>
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link PitWindowPlan}.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param currentLap        current 1-based race lap number
     * @param telemetrySnapshot canonical flat dotted telemetry snapshot
     * @return optimal immutable {@link PitWindowPlan}
     * @throws NullPointerException     if {@code telemetrySnapshot} is null
     * @throws IllegalArgumentException if {@code currentLap < 1} or the snapshot violates schema/physical bounds
     */
    public PitWindowPlan planFromTelemetry(int currentLap, Map<String, Object> telemetrySnapshot) {
        assert checkRep();
        PitWindowState state = PitWindowState.fromTelemetrySnapshot(currentLap, telemetrySnapshot);
        PitWindowPlan plan = planOptimalWindow(state);
        assert checkRep();
        return plan;
    }

    /**
     * Recursively explores feasible multi-lap stay-out and pit-stop windows from {@code initialState}
     * up to {@code Math.min(initialState.lapsRemaining(), maxLookaheadLaps)} laps and at most
     * {@code maxStopsAllowed} pit stops, returning the minimum-cost compliant strategy.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code initialState != null}.</li>
     *   <li>{@code 0 <= maxLookaheadLaps <= MAX_LOOKAHEAD_LAPS}.</li>
     *   <li>{@code 0 <= maxStopsAllowed <= MAX_STOPS_ALLOWED}.</li>
     * </ul>
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link PitWindowPlan} with
     *       {@code plan.horizonLapsEvaluated() == Math.min(initialState.lapsRemaining(), maxLookaheadLaps)}.</li>
     *   <li>{@code plan.plannedStops().size() <= maxStopsAllowed}.</li>
     *   <li>If {@code !initialState.pitLaneOpen()} or {@code maxStopsAllowed == 0} or
     *       {@code plan.horizonLapsEvaluated() == 0}, then {@code plan.plannedStops().isEmpty()}.</li>
     *   <li>{@code plan.statesExplored() >= 1}.</li>
     * </ul>
     *
     * @param initialState     immutable starting vehicle and race state
     * @param maxLookaheadLaps maximum number of future laps to explore in {@code [0, MAX_LOOKAHEAD_LAPS]}
     * @param maxStopsAllowed  maximum number of pit stops permitted in {@code [0, MAX_STOPS_ALLOWED]}
     * @return optimal immutable {@link PitWindowPlan}
     * @throws NullPointerException     if {@code initialState} is null
     * @throws IllegalArgumentException if {@code maxLookaheadLaps} or {@code maxStopsAllowed} is out of bounds
     */
    public PitWindowPlan planOptimalWindow(
            PitWindowState initialState,
            int maxLookaheadLaps,
            int maxStopsAllowed
    ) {
        assert checkRep();
        Objects.requireNonNull(initialState, "initialState must not be null");
        if (maxLookaheadLaps < 0 || maxLookaheadLaps > MAX_LOOKAHEAD_LAPS) {
            throw new IllegalArgumentException(
                    "maxLookaheadLaps must be in [0, " + MAX_LOOKAHEAD_LAPS + "], got: " + maxLookaheadLaps);
        }
        if (maxStopsAllowed < 0 || maxStopsAllowed > MAX_STOPS_ALLOWED) {
            throw new IllegalArgumentException(
                    "maxStopsAllowed must be in [0, " + MAX_STOPS_ALLOWED + "], got: " + maxStopsAllowed);
        }

        int effectiveHorizon = Math.min(initialState.lapsRemaining(), maxLookaheadLaps);
        SearchContext context = new SearchContext();
        List<PitStopDecision> activeStops = new ArrayList<>(maxStopsAllowed);

        explore(
                initialState,
                effectiveHorizon,
                maxStopsAllowed,
                0.0,
                0.0,
                initialState.needsFuelSaving(),
                activeStops,
                context
        );

        PitWindowPlan result = buildPlan(context, effectiveHorizon);
        assert checkRep();
        return result;
    }

    /*
     * ============================================================================
     * TERMINATION PROOF (Well-Founded Induction on Natural Measure M)
     * ============================================================================
     * Let M(remainingHorizon) = remainingHorizon be the termination measure,
     * representing the number of future laps still to be simulated in the
     * current planning window.
     *
     * 1. Lower Bound (Well-Founded Domain):
     *    At entry, effectiveHorizon = Math.min(initialState.lapsRemaining(), maxLookaheadLaps) >= 0.
     *    Every recursive call is guarded by remainingHorizon > 0, so M is always
     *    a non-negative integer in N = {0, 1, 2, ...}.
     *
     * 2. Base Cases (No Recursive Calls):
     *    - Base Case 1 (Horizon Exhausted): remainingHorizon == 0.
     *      Evaluates terminal compliance (two-compound rule and 1.2 kg FIA fuel
     *      sample reserve when lapsRemaining == 0), updates the best leaf if
     *      strictly improved, and returns immediately.
     *    - Base Case 2 (Safe Branch-and-Bound Prune):
     *      accumulatedObjectiveScore >= context.bestObjectiveScore - TIE_EPSILON.
     *      Because every lap time (> 0), pit-lane loss (>= 0), and regulatory or
     *      blowout penalty (>= 0) is strictly non-negative, accumulatedObjectiveScore
     *      is monotonically non-decreasing along any extension. Thus no descendant
     *      can beat bestObjectiveScore, and the call returns immediately.
     *
     * 3. Strict Decrease on Every Recursive Step (remainingHorizon > 0):
     *    - Stay-Out Branch: simulates 1 lap on current tyres and recurses with
     *      remainingHorizon - 1 (M strictly decreases by 1).
     *    - Pit-Stop Branches: executed only when stopsRemaining > 0 and
     *      state.pitLaneOpen() == true, over a finite candidate set of at most
     *      3 compounds (DRY_CANDIDATES.size() == 3, WET_CANDIDATES.size() == 2).
     *      Each branch simulates the in-lap plus pit stop onto fresh tyres and
     *      recurses with (remainingHorizon - 1, stopsRemaining - 1), strictly
     *      decreasing M by 1 (and stopsRemaining by 1).
     *
     * 4. Finite Branching Factor:
     *    Each recursive call spawns at most 1 stay-out child + 3 compound pit
     *    children (<= 4 children total).
     *
     * Conclusion:
     *    Because M in N strictly decreases by 1 on every recursive call and the
     *    branching factor is bounded by 4, every recursion path reaches a base
     *    case within at most effectiveHorizon stack frames. Hence explore(...)
     *    is guaranteed to terminate on all valid inputs.
     * ============================================================================
     */
    private void explore(
            PitWindowState state,
            int remainingHorizon,
            int stopsRemaining,
            double accumulatedTimeSec,
            double accumulatedObjectiveScore,
            boolean fuelSavingSoFar,
            List<PitStopDecision> currentStops,
            SearchContext context
    ) {
        context.statesExplored++;

        // Base Case 2: safe branch-and-bound prune (monotonically non-decreasing score)
        if (accumulatedObjectiveScore >= context.bestObjectiveScore - TIE_EPSILON) {
            return;
        }

        // Base Case 1: planning horizon (or race distance) reached
        if (remainingHorizon == 0) {
            double terminalPenalty = 0.0;
            boolean twoCompoundCompliant = !state.requiresSecondDryCompound();
            boolean fuelReserveBreached = state.fuelKg() < PitWindowState.FIA_FUEL_RESERVE_KG;
            boolean finalFuelSaving = fuelSavingSoFar || state.needsFuelSaving() || fuelReserveBreached;

            if (state.lapsRemaining() == 0) {
                if (!twoCompoundCompliant) {
                    terminalPenalty += TWO_COMPOUND_VIOLATION_PENALTY_SEC;
                }
                if (fuelReserveBreached) {
                    terminalPenalty += FUEL_RESERVE_VIOLATION_PENALTY_SEC;
                }
            }

            double finalObjectiveScore = accumulatedObjectiveScore + terminalPenalty;
            if (finalObjectiveScore < context.bestObjectiveScore - TIE_EPSILON) {
                context.recordBest(
                        finalObjectiveScore,
                        accumulatedTimeSec,
                        state.tireWearPct(),
                        state.fuelKg(),
                        finalFuelSaving,
                        twoCompoundCompliant,
                        List.copyOf(currentStops)
                );
            }
            return;
        }

        // --- Recursive Step: advance one lap from state ---
        boolean savingThisLap = state.needsFuelSaving();
        double burnThisLap = savingThisLap
                ? state.fuelBurnPerLap() * LIFT_AND_COAST_BURN_FACTOR
                : state.fuelBurnPerLap();
        double lapTimeSec = computeLapTime(state, savingThisLap);
        double wearAtLapEnd = Math.min(100.0, state.tireWearPct() + state.compound().baseWearPerLap());
        int completedLapsOnSet = state.lapsOnSet() + 1;
        double nextFuelKg = Math.max(0.0, state.fuelKg() - burnThisLap);
        boolean nextFuelSaving = fuelSavingSoFar || savingThisLap;

        double lapPenalty = 0.0;
        if (state.fuelKg() < burnThisLap) {
            lapPenalty += FUEL_RESERVE_VIOLATION_PENALTY_SEC;
        }
        if (state.stintCap() > 0 && completedLapsOnSet > state.stintCap()) {
            lapPenalty += STINT_CAP_VIOLATION_PENALTY_SEC;
        }
        if (state.tireWearPct() >= 100.0 || wearAtLapEnd >= 100.0) {
            lapPenalty += BLOWOUT_WEAR_PENALTY_SEC;
        }

        // Branch 1: Stay out on current tyre set
        PitWindowState stayOutState = new PitWindowState(
                state.currentLap() + 1,
                state.lapsRemaining() - 1,
                state.compound(),
                wearAtLapEnd,
                completedLapsOnSet,
                state.stintCap(),
                nextFuelKg,
                state.fuelBurnPerLap(),
                state.wetRace(),
                state.dryCompoundsUsed(),
                state.pitLaneOpen(),
                state.pitLossSeconds()
        );
        explore(
                stayOutState,
                remainingHorizon - 1,
                stopsRemaining,
                accumulatedTimeSec + lapTimeSec,
                accumulatedObjectiveScore + lapTimeSec + lapPenalty,
                nextFuelSaving,
                currentStops,
                context
        );

        // Branch 2: Pit at the end of currentLap onto each eligible candidate compound
        if (stopsRemaining > 0 && state.pitLaneOpen() && shouldExplorePitOnThisLap(state)) {
            List<TireCompound> candidates = state.wetRace() ? WET_CANDIDATES : DRY_CANDIDATES;
            for (TireCompound nextCompound : candidates) {
                int nextDryCompoundsUsed = updateDryCompoundsUsed(state, nextCompound);
                PitWindowState pittedState = new PitWindowState(
                        state.currentLap() + 1,
                        state.lapsRemaining() - 1,
                        nextCompound,
                        0.0,
                        0,
                        state.stintCap(),
                        nextFuelKg,
                        state.fuelBurnPerLap(),
                        state.wetRace(),
                        nextDryCompoundsUsed,
                        state.pitLaneOpen(),
                        state.pitLossSeconds()
                );

                PitStopDecision decision = new PitStopDecision(
                        state.currentLap(),
                        nextCompound,
                        classifyPitReason(state, nextCompound),
                        wearAtLapEnd
                );

                currentStops.add(decision);
                explore(
                        pittedState,
                        remainingHorizon - 1,
                        stopsRemaining - 1,
                        accumulatedTimeSec + lapTimeSec + state.pitLossSeconds(),
                        accumulatedObjectiveScore + lapTimeSec + state.pitLossSeconds() + lapPenalty,
                        nextFuelSaving,
                        currentStops,
                        context
                );
                currentStops.remove(currentStops.size() - 1);
            }
        }
    }

    private static boolean shouldExplorePitOnThisLap(PitWindowState state) {
        // Avoid pitting on the final lap unless needed to satisfy the mandatory two-compound rule.
        if (state.lapsRemaining() <= 1 && !state.requiresSecondDryCompound()) {
            return false;
        }
        // Avoid back-to-back stops on brand-new tyres unless forced by stint cap or two-compound rule.
        return state.lapsOnSet() > 0 || state.atStintCapLimit() || state.requiresSecondDryCompound();
    }

    private static double computeLapTime(PitWindowState state, boolean savingThisLap) {
        double wearPct = state.tireWearPct();
        double wearPenalty = wearPct * state.compound().wearPacePenaltyFactor();
        if (wearPct > WEAR_CLIFF_THRESHOLD_PCT) {
            wearPenalty += (wearPct - WEAR_CLIFF_THRESHOLD_PCT) * WEAR_CLIFF_EXTRA_PENALTY_PER_PCT;
        }
        double fuelWeightPenalty = state.fuelKg() * FUEL_WEIGHT_PENALTY_PER_KG;
        double fuelSavingPenalty = savingThisLap ? LIFT_AND_COAST_TIME_PENALTY_SEC : 0.0;
        return BASE_LAP_TIME_SEC
                + state.compound().baseLapDeltaSec()
                + wearPenalty
                + fuelWeightPenalty
                + fuelSavingPenalty;
    }

    private static int updateDryCompoundsUsed(PitWindowState state, TireCompound nextCompound) {
        if (!nextCompound.isDry()) {
            return state.dryCompoundsUsed();
        }
        if (state.dryCompoundsUsed() == 0) {
            return 1;
        }
        if (nextCompound != state.compound()) {
            return Math.min(3, state.dryCompoundsUsed() + 1);
        }
        return state.dryCompoundsUsed();
    }

    private static String classifyPitReason(PitWindowState state, TireCompound nextCompound) {
        if (state.atStintCapLimit()) {
            return "MANDATORY_STINT_CAP";
        }
        if (state.requiresSecondDryCompound()
                && nextCompound.isDry()
                && nextCompound != state.compound()
                && state.lapsRemaining() <= 4) {
            return "MANDATORY_TWO_COMPOUND";
        }
        if (state.pitLossSeconds() <= PitWindowState.VSC_PIT_LOSS_SEC) {
            return "SC_CHEAP_WINDOW";
        }
        if (state.tireWearPct() >= 65.0) {
            return "HIGH_WEAR_WINDOW";
        }
        return "OPTIMAL_PACE_WINDOW";
    }

    private static PitWindowPlan buildPlan(SearchContext context, int effectiveHorizon) {
        String summary = formatSummary(
                context.bestStops,
                effectiveHorizon,
                context.bestProjectedTimeSec,
                context.bestFinalWearPct,
                context.bestRemainingFuelKg,
                context.bestFuelSavingRequired
        );
        return new PitWindowPlan(
                context.bestStops,
                context.bestProjectedTimeSec,
                context.bestFinalWearPct,
                context.bestRemainingFuelKg,
                context.bestFuelSavingRequired,
                context.bestTwoCompoundCompliant,
                effectiveHorizon,
                context.statesExplored,
                summary
        );
    }

    private static String formatSummary(
            List<PitStopDecision> stops,
            int horizonLaps,
            double totalTimeSec,
            double finalWearPct,
            double remainingFuelKg,
            boolean fuelSavingRequired
    ) {
        String fuelTag = fuelSavingRequired ? ", LIFT & COAST" : "";
        if (stops.isEmpty()) {
            return String.format(
                    Locale.ROOT,
                    "Stay out over %d-lap horizon (projected %.1fs, final wear %.1f%%, fuel %.1f kg%s)",
                    horizonLaps,
                    totalTimeSec,
                    finalWearPct,
                    remainingFuelKg,
                    fuelTag
            );
        }
        StringBuilder stopList = new StringBuilder();
        for (int i = 0; i < stops.size(); i++) {
            PitStopDecision stop = stops.get(i);
            if (i > 0) {
                stopList.append(", ");
            }
            stopList.append("L").append(stop.lapNumber())
                    .append("->").append(stop.targetCompound().name())
                    .append(" (").append(stop.reason()).append(")");
        }
        return String.format(
                Locale.ROOT,
                "Plan %d stop(s): [%s] over %d-lap horizon (projected %.1fs, final wear %.1f%%, fuel %.1f kg%s)",
                stops.size(),
                stopList,
                horizonLaps,
                totalTimeSec,
                finalWearPct,
                remainingFuelKg,
                fuelTag
        );
    }

    private boolean checkRep() {
        return defaultLookaheadLaps >= 1
                && defaultLookaheadLaps <= MAX_LOOKAHEAD_LAPS
                && defaultMaxStops >= 0
                && defaultMaxStops <= MAX_STOPS_ALLOWED;
    }

    /**
     * Stack-confined per-invocation search accumulator ensuring zero shared mutable state
     * across concurrent calls to {@link RecursivePitPlanner#planOptimalWindow}.
     */
    private static final class SearchContext {
        private double bestObjectiveScore = Double.POSITIVE_INFINITY;
        private double bestProjectedTimeSec = 0.0;
        private double bestFinalWearPct = 0.0;
        private double bestRemainingFuelKg = 0.0;
        private boolean bestFuelSavingRequired = false;
        private boolean bestTwoCompoundCompliant = true;
        private List<PitStopDecision> bestStops = List.of();
        private int statesExplored = 0;

        private void recordBest(
                double objectiveScore,
                double projectedTimeSec,
                double finalWearPct,
                double remainingFuelKg,
                boolean fuelSavingRequired,
                boolean twoCompoundCompliant,
                List<PitStopDecision> stops
        ) {
            this.bestObjectiveScore = objectiveScore;
            this.bestProjectedTimeSec = projectedTimeSec;
            this.bestFinalWearPct = finalWearPct;
            this.bestRemainingFuelKg = remainingFuelKg;
            this.bestFuelSavingRequired = fuelSavingRequired;
            this.bestTwoCompoundCompliant = twoCompoundCompliant;
            this.bestStops = stops;
        }
    }
}
