package com.turbologic.sim;

import com.turbologic.concurrency.TrackStatusSnapshot;
import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioInterpretation;
import com.turbologic.strategy.TireCompound;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe live Silverstone Grand Prix telemetry simulator generating all 26 canonical
 * dotted telemetry fields ({@code tire.*}, never {@code tyre.*}) within TurboLogic's four
 * mandatory physical bounds for 2 to 8 concurrent race cars.
 *
 * <p>Supports interactive Pit-Wall scenario triggers: Rain, Safety Car, Pit Lane Close,
 * Fuel Critical, Puncture, Play/Pause, dynamic car scaling, and driver radio tag injection.
 *
 * <p><b>Thread-Safety Argument:</b><br>
 * All mutable track state and per-car physics state are guarded by the private final
 * {@link ReentrantLock} {@code lock}. Every snapshot returned via {@link #advanceCarTick(String)}
 * or {@link #getTrackStatus()} is completely immutable.
 */
public final class SilverstoneTelemetrySimulator {

    /** Total Silverstone Grand Prix race distance in laps. */
    public static final int SILVERSTONE_TOTAL_LAPS = 52;

    /** Minimum supported active car count. */
    public static final int MIN_CARS = 2;

    /** Maximum supported active car count. */
    public static final int MAX_CARS = 8;

    private static final double BASE_PROGRESS_PER_TICK = 0.015;
    private static final double SC_PROGRESS_MULTIPLIER = 0.55;
    private static final double WET_PROGRESS_MULTIPLIER = 0.88;
    private static final double RED_FLAG_PROGRESS_MULTIPLIER = 0.0;
    private static final int PIT_LANE_DURATION_TICKS = 10;

    private static final List<CarProfile> GRID_PROFILES = List.of(
            new CarProfile("CAR-01", "VER", TireCompound.MEDIUM, 0.42, 1.62),
            new CarProfile("CAR-02", "HAM", TireCompound.SOFT, 0.34, 1.58),
            new CarProfile("CAR-03", "NOR", TireCompound.MEDIUM, 0.26, 1.60),
            new CarProfile("CAR-04", "LEC", TireCompound.HARD, 0.18, 1.56),
            new CarProfile("CAR-05", "PIA", TireCompound.MEDIUM, 0.12, 1.61),
            new CarProfile("CAR-06", "RUS", TireCompound.SOFT, 0.07, 1.59),
            new CarProfile("CAR-07", "ALO", TireCompound.HARD, 0.03, 1.55),
            new CarProfile("CAR-08", "SAI", TireCompound.MEDIUM, 0.00, 1.60)
    );

    private static final Set<String> VALID_FLAGS = Set.of("GREEN", "VSC", "SC", "RED");

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, MutableCarPhysics> cars = new LinkedHashMap<>();

    private String trackFlag = "GREEN";
    private boolean pitOpen = true;
    private double trackWetness = 0.0;
    private boolean lowGrip = false;
    private boolean wetRace = false;
    private boolean paused = false;

    /**
     * Constructs a {@code SilverstoneTelemetrySimulator} initialized with {@code initialCarCount}
     * cars on a dry green-flag Silverstone track.
     *
     * <p><b>Preconditions:</b> {@code MIN_CARS <= initialCarCount <= MAX_CARS}.
     * <p><b>Postconditions:</b> Exactly {@code initialCarCount} cars ({@code CAR-01..CAR-0N})
     * are initialized within all physical telemetry bounds.
     *
     * @param initialCarCount initial number of concurrent cars in {@code [2, 8]}
     * @throws IllegalArgumentException if {@code initialCarCount} is outside {@code [2, 8]}
     */
    public SilverstoneTelemetrySimulator(int initialCarCount) {
        ensureCarCount(initialCarCount);
    }

    /**
     * Ensures the active grid contains exactly {@code carCount} cars ({@code CAR-01..CAR-0N})
     * without resetting the physics state of cars that remain active.
     *
     * <p><b>Preconditions:</b> {@code MIN_CARS <= carCount <= MAX_CARS}.
     * <p><b>Postconditions:</b> Returns an unmodifiable ordered list of {@code carCount} active car IDs.
     *
     * @param carCount desired number of active cars in {@code [2, 8]}
     * @return immutable ordered list of active car identifiers
     * @throws IllegalArgumentException if {@code carCount} is outside {@code [2, 8]}
     */
    public List<String> ensureCarCount(int carCount) {
        if (carCount < MIN_CARS || carCount > MAX_CARS) {
            throw new IllegalArgumentException(
                    "carCount must be in [" + MIN_CARS + ", " + MAX_CARS + "], got: " + carCount);
        }
        lock.lock();
        try {
            List<String> activeIds = new ArrayList<>(carCount);
            for (int i = 0; i < carCount; i++) {
                CarProfile profile = GRID_PROFILES.get(i);
                activeIds.add(profile.carId);
                cars.computeIfAbsent(profile.carId, ignored -> new MutableCarPhysics(profile));
            }
            cars.keySet().retainAll(activeIds);
            return List.copyOf(activeIds);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns an immutable ordered list of all currently registered car IDs.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returned list is unmodifiable and has size in {@code [MIN_CARS, MAX_CARS]}.
     *
     * @return immutable list of active car IDs
     */
    public List<String> getActiveCarIds() {
        lock.lock();
        try {
            return List.copyOf(cars.keySet());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Advances the physics state of {@code carId} by one simulation tick (unless paused) and
     * returns an immutable {@link CarTickResult} containing all 26 canonical telemetry fields.
     *
     * <p><b>Preconditions:</b> {@code carId} is non-null and registered in this simulator.
     * <p><b>Postconditions:</b> Returns a valid immutable {@link CarTickResult} whose telemetry map
     * contains all 26 canonical keys within all physical bounds.
     *
     * @param carId unique identifier of the car to advance
     * @return immutable {@link CarTickResult}
     * @throws NullPointerException     if {@code carId} is null
     * @throws IllegalArgumentException if {@code carId} is not an active car in this simulator
     */
    public CarTickResult advanceCarTick(String carId) {
        Objects.requireNonNull(carId, "carId must not be null");
        lock.lock();
        try {
            MutableCarPhysics car = requireCar(carId);
            boolean lapCompleted = false;

            if (!paused && car.lapsLeft > 0) {
                if (car.pitTicksRemaining > 0) {
                    car.pitTicksRemaining--;
                    car.inPit = car.pitTicksRemaining > 0;
                } else {
                    car.inPit = false;
                    double speedMultiplier = computeSpeedMultiplier(car);
                    double deltaProgress = BASE_PROGRESS_PER_TICK * speedMultiplier;
                    double nextProgress = car.trackProgress + deltaProgress;
                    if (nextProgress >= 1.0) {
                        car.trackProgress = nextProgress - 1.0;
                        car.lap++;
                        car.lapsLeft = Math.max(0, car.lapsLeft - 1);
                        car.lapsOnSet++;
                        lapCompleted = true;
                        applyLapCompletionPhysics(car);
                    } else {
                        car.trackProgress = nextProgress;
                        applyIntraLapPhysics(car, deltaProgress);
                    }
                }
            }

            updateRelativeGaps(car);
            TrackStatusSnapshot status = snapshotTrackStatusUnlocked();
            Map<String, Object> telemetry = buildCanonicalTelemetryUnlocked(car);

            // Auto-expire one-shot radio tags after a few ticks unless pressure still confirms puncture
            if (!"NONE".equals(car.radioTag)) {
                car.radioTagTicksRemaining--;
                if (car.radioTagTicksRemaining <= 0 && !(car.tirePressurePsi <= 17.5 && "PUNCTURE".equals(car.radioTag))) {
                    car.radioTag = "NONE";
                }
            }

            return new CarTickResult(
                    car.carId,
                    car.driverCode,
                    car.lap,
                    clamp(car.trackProgress, 0.0, 1.0),
                    car.inPit,
                    lapCompleted,
                    telemetry,
                    status,
                    car.latestRadio
            );
        } finally {
            lock.unlock();
        }
    }

    /**
     * Applies approved actions from an {@link EvaluationReport} back to {@code carId}'s live
     * simulation state (executing pit stops, fuel saving, and energy deployment modes).
     *
     * <p><b>Preconditions:</b> {@code carId} is registered and {@code report != null}.
     * <p><b>Postconditions:</b> Only actions present in {@code report.executedActions()} mutate
     * car physics; all 4 physical bounds remain strictly preserved.
     *
     * @param carId  car identifier receiving approved actions
     * @param report immutable rule evaluation report from {@link com.turbologic.shared.RuleEngine}
     * @throws NullPointerException     if {@code carId} or {@code report} is null
     * @throws IllegalArgumentException if {@code carId} is unknown
     */
    public void applyApprovedActions(String carId, EvaluationReport report) {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(report, "report must not be null");
        lock.lock();
        try {
            MutableCarPhysics car = requireCar(carId);
            boolean fuelSavingEnforced = false;
            String nextMode = "BALANCED";

            for (ActionRecord action : report.executedActions()) {
                switch (action.actionType()) {
                    case "PROPOSE_PIT" -> {
                        if (pitOpen && !car.inPit) {
                            TireCompound target = resolvePitTargetCompound(car, action.arguments());
                            executePitStopUnlocked(car, target);
                        }
                    }
                    case "ENFORCE" -> {
                        if (!action.arguments().isEmpty() && "LIFT_AND_COAST".equals(action.arguments().get(0))) {
                            fuelSavingEnforced = true;
                        }
                    }
                    case "SET_MODE" -> {
                        if (!action.arguments().isEmpty()) {
                            nextMode = action.arguments().get(0);
                        }
                    }
                    default -> {
                        // VETO, HOLD_POSITION, RADIO do not alter physical actuators directly
                    }
                }
            }

            car.fuelSavingActive = fuelSavingEnforced;
            car.activeMode = nextMode;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Toggles rain conditions at Silverstone between dry ({@code wetness = 0}) and heavy rain
     * ({@code wetness = 48.0, lowGrip = true, wetRace = true}).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the updated immutable {@link TrackStatusSnapshot}.
     *
     * @return updated track status snapshot
     */
    public TrackStatusSnapshot toggleRain() {
        lock.lock();
        try {
            if (trackWetness >= 30.0) {
                trackWetness = 0.0;
                lowGrip = false;
            } else {
                trackWetness = 48.0;
                lowGrip = true;
                wetRace = true;
            }
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Toggles between Full Safety Car ({@code "SC"}) and Green Flag ({@code "GREEN"}).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the updated immutable {@link TrackStatusSnapshot}.
     *
     * @return updated track status snapshot
     */
    public TrackStatusSnapshot toggleSafetyCar() {
        lock.lock();
        try {
            trackFlag = "SC".equals(trackFlag) ? "GREEN" : "SC";
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Sets the active FIA track status flag explicitly ({@code GREEN}, {@code VSC}, {@code SC}, or {@code RED}).
     *
     * <p><b>Preconditions:</b> {@code flag} is non-null and a valid FIA track flag.
     * <p><b>Postconditions:</b> Returns the updated immutable {@link TrackStatusSnapshot}.
     *
     * @param flag desired FIA track flag
     * @return updated track status snapshot
     * @throws NullPointerException     if {@code flag} is null
     * @throws IllegalArgumentException if {@code flag} is not one of {@code GREEN, VSC, SC, RED}
     */
    public TrackStatusSnapshot setTrackFlag(String flag) {
        Objects.requireNonNull(flag, "flag must not be null");
        String normalized = flag.trim().toUpperCase(Locale.ROOT);
        if (!VALID_FLAGS.contains(normalized)) {
            throw new IllegalArgumentException("Unsupported track flag: " + flag);
        }
        lock.lock();
        try {
            this.trackFlag = normalized;
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Toggles whether the Silverstone pit lane is open or closed by Race Control.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getTrackStatus().pitOpen()} is inverted.
     *
     * @return updated track status snapshot
     */
    public TrackStatusSnapshot togglePitLaneClosed() {
        lock.lock();
        try {
            this.pitOpen = !this.pitOpen;
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Explicitly opens or closes the Silverstone pit lane.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code getTrackStatus().pitOpen() == open}.
     *
     * @param open {@code true} to open pit lane; {@code false} to close it
     * @return updated track status snapshot
     */
    public TrackStatusSnapshot setPitLaneOpen(boolean open) {
        lock.lock();
        try {
            this.pitOpen = open;
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Drops {@code carId}'s onboard fuel slightly below the 1.2 kg FIA sample reserve threshold
     * so {@code FuelSampleReserveInvariant} triggers immediately on the next cycle.
     *
     * <p><b>Preconditions:</b> {@code carId} is registered in this simulator.
     * <p><b>Postconditions:</b> {@code fuel.kg >= 0.5} and
     * {@code fuel.kg < (race.laps_left * fuel.burn_per_lap) + 1.2}.
     *
     * @param carId target car identifier
     * @throws NullPointerException     if {@code carId} is null
     * @throws IllegalArgumentException if {@code carId} is unknown
     */
    public void triggerFuelCritical(String carId) {
        Objects.requireNonNull(carId, "carId must not be null");
        lock.lock();
        try {
            MutableCarPhysics car = requireCar(carId);
            double requiredWithReserve = (car.lapsLeft * car.fuelBurnPerLap) + 1.2;
            car.fuelKg = Math.max(0.5, requiredWithReserve - 1.0);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Triggers a confirmed puncture on {@code carId} (low tyre pressure {@code <= 17.5 psi}
     * fused with {@code radio.tag = "PUNCTURE"}).
     *
     * <p><b>Preconditions:</b> {@code carId} is registered in this simulator.
     * <p><b>Postconditions:</b> Tyre pressure is set to {@code 15.5 psi}, wear rises safely within
     * {@code [0.0, 100.0]}, and {@code radio.tag} is set to {@code "PUNCTURE"}.
     *
     * @param carId target car identifier
     * @throws NullPointerException     if {@code carId} is null
     * @throws IllegalArgumentException if {@code carId} is unknown
     */
    public void triggerPuncture(String carId) {
        Objects.requireNonNull(carId, "carId must not be null");
        lock.lock();
        try {
            MutableCarPhysics car = requireCar(carId);
            car.tirePressurePsi = 15.5;
            car.tireWear = clamp(Math.max(car.tireWear, 78.0), 0.0, 100.0);
            car.radioTag = "PUNCTURE";
            car.radioTagTicksRemaining = 6;
            car.latestRadio = new RadioInterpretation(
                    "Rear left puncture, severe vibration!", "PUNCTURE", "FALLBACK", 0L);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Injects a structured {@code radio.tag} into {@code carId} for subsequent evaluation cycles.
     *
     * <p><b>Preconditions:</b> {@code carId} is registered and {@code radioTag} is non-null and non-blank.
     * <p><b>Postconditions:</b> The car's next telemetry snapshot emits the normalized {@code radioTag}.
     *
     * @param carId    target car identifier
     * @param radioTag canonical radio tag (e.g., {@code "PUNCTURE"}, {@code "RAIN_HEAVY"}, {@code "GRAINING"})
     * @throws NullPointerException     if {@code carId} or {@code radioTag} is null
     * @throws IllegalArgumentException if {@code carId} is unknown or {@code radioTag} is blank
     */
    public void injectRadioTag(String carId, String radioTag) {
        Objects.requireNonNull(radioTag, "radioTag must not be null");
        if (radioTag.isBlank()) {
            throw new IllegalArgumentException("radioTag must not be blank");
        }
        String normalized = radioTag.trim().toUpperCase(Locale.ROOT);
        injectRadioInterpretation(carId, new RadioInterpretation(normalized, normalized, "FALLBACK", 0L));
    }

    /**
     * Injects a full {@link RadioInterpretation} from the start-hook {@code RadioInterpreter}
     * into {@code carId} for subsequent evaluation cycles.
     *
     * <p><b>Preconditions:</b> {@code carId} is registered and {@code interpretation != null}.
     * <p><b>Postconditions:</b> The car stores {@code interpretation} and emits
     * {@code interpretation.extractedTag()} as {@code radio.tag}.
     *
     * @param carId          target car identifier
     * @param interpretation immutable radio interpretation result
     * @throws NullPointerException     if {@code carId} or {@code interpretation} is null
     * @throws IllegalArgumentException if {@code carId} is unknown
     */
    public void injectRadioInterpretation(String carId, RadioInterpretation interpretation) {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(interpretation, "interpretation must not be null");
        lock.lock();
        try {
            MutableCarPhysics car = requireCar(carId);
            String tag = interpretation.extractedTag().isBlank()
                    ? "NONE"
                    : interpretation.extractedTag().trim().toUpperCase(Locale.ROOT);
            car.radioTag = tag;
            car.radioTagTicksRemaining = 5;
            car.latestRadio = interpretation;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Pauses or resumes live lap progression across all simulated cars.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> {@code isPaused() == paused}.
     *
     * @param paused {@code true} to pause progression; {@code false} to resume
     */
    public void setPaused(boolean paused) {
        lock.lock();
        try {
            this.paused = paused;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reports whether simulation progression is currently paused.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns the current pause state.
     *
     * @return {@code true} if paused
     */
    public boolean isPaused() {
        lock.lock();
        try {
            return paused;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns an immutable snapshot of current Silverstone track conditions.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null immutable {@link TrackStatusSnapshot}.
     *
     * @return current track status snapshot
     */
    public TrackStatusSnapshot getTrackStatus() {
        lock.lock();
        try {
            return snapshotTrackStatusUnlocked();
        } finally {
            lock.unlock();
        }
    }

    private MutableCarPhysics requireCar(String carId) {
        MutableCarPhysics car = cars.get(carId);
        if (car == null) {
            throw new IllegalArgumentException("Unknown carId in simulator: " + carId);
        }
        return car;
    }

    private double computeSpeedMultiplier(MutableCarPhysics car) {
        if ("RED".equals(trackFlag)) {
            return RED_FLAG_PROGRESS_MULTIPLIER;
        }
        double mult = 1.0;
        if ("SC".equals(trackFlag) || "VSC".equals(trackFlag)) {
            mult *= SC_PROGRESS_MULTIPLIER;
        }
        if (trackWetness >= 30.0) {
            mult *= WET_PROGRESS_MULTIPLIER;
        }
        if ("OVERTAKE_MODE".equals(car.activeMode) || "PUSH_MODE".equals(car.activeMode)) {
            mult *= 1.06;
        } else if (car.fuelSavingActive) {
            mult *= 0.94;
        }
        double wearSlowdown = 1.0 - (car.tireWear / 100.0) * 0.10;
        return Math.max(0.25, mult * wearSlowdown);
    }

    private void applyIntraLapPhysics(MutableCarPhysics car, double deltaProgress) {
        double wearGain = car.compound.baseWearPerLap() * deltaProgress;
        car.tireWear = clamp(car.tireWear + wearGain, 0.0, 100.0);

        double burnFactor = car.fuelSavingActive ? 0.85 : 1.0;
        car.fuelKg = Math.max(0.0, car.fuelKg - (car.fuelBurnPerLap * burnFactor * deltaProgress));

        double ersDelta;
        if ("RECHARGE_SUPER_CLIP".equals(car.activeMode)) {
            ersDelta = 18.0 * deltaProgress;
        } else if ("OVERTAKE_MODE".equals(car.activeMode) || "PUSH_MODE".equals(car.activeMode)) {
            ersDelta = -16.0 * deltaProgress;
        } else {
            ersDelta = (car.trackProgress < 0.5 ? -6.0 : 7.0) * deltaProgress;
        }
        car.ersBatteryPct = clamp(car.ersBatteryPct + ersDelta, 0.0, 100.0);

        double targetTemp = trackWetness >= 30.0 ? 86.0 : 94.0 + (car.tireWear * 0.14);
        car.carcassTemp = car.carcassTemp + (targetTemp - car.carcassTemp) * 0.25;
        car.sectorLossSec = Math.max(0.0, (car.tireWear / 100.0) * 1.4 + (trackWetness >= 35.0 && car.compound.isDry() ? 2.1 : 0.0));
        car.lapDelta = Math.max(0.0, (car.tireWear / 100.0) * 0.85);
    }

    private void applyLapCompletionPhysics(MutableCarPhysics car) {
        double burnFactor = car.fuelSavingActive ? 0.85 : 1.0;
        car.fuelKg = Math.max(0.0, car.fuelKg - (car.fuelBurnPerLap * burnFactor * 0.15));
        car.tireWear = clamp(car.tireWear + (car.compound.baseWearPerLap() * 0.15), 0.0, 100.0);
        car.ersBatteryPct = clamp(car.ersBatteryPct + 4.0, 0.0, 100.0);
    }

    private void updateRelativeGaps(MutableCarPhysics target) {
        double targetTotal = target.lap + target.trackProgress;
        double minAhead = 9.5;
        double minBehind = 9.5;
        for (MutableCarPhysics other : cars.values()) {
            if (other == target) {
                continue;
            }
            double diffLaps = (other.lap + other.trackProgress) - targetTotal;
            double diffSec = Math.abs(diffLaps) * 90.0;
            if (diffLaps > 0.0 && diffSec < minAhead) {
                minAhead = diffSec;
            } else if (diffLaps < 0.0 && diffSec < minBehind) {
                minBehind = diffSec;
            }
        }
        target.gapAhead = round2(minAhead);
        target.gapBehind = round2(minBehind);
        target.rejoinTraffic = minBehind < 2.2;
    }

    private TireCompound resolvePitTargetCompound(MutableCarPhysics car, List<String> args) {
        if (trackWetness >= 35.0) {
            return TireCompound.INTERMEDIATE;
        }
        if (args.size() >= 2) {
            String requested = args.get(1).trim().toUpperCase(Locale.ROOT);
            switch (requested) {
                case "SOFT" -> {
                    return TireCompound.SOFT;
                }
                case "MEDIUM" -> {
                    return TireCompound.MEDIUM;
                }
                case "HARD" -> {
                    return TireCompound.HARD;
                }
                case "INTERMEDIATE" -> {
                    return TireCompound.INTERMEDIATE;
                }
                case "WET" -> {
                    return TireCompound.WET;
                }
                default -> {
                    // FRESH_SET, NEXT_AVAILABLE, ALTERNATE_DRY, FRESH_OPTIMAL
                }
            }
        }
        if (car.compound == TireCompound.HARD) {
            return TireCompound.MEDIUM;
        }
        return TireCompound.HARD;
    }

    private void executePitStopUnlocked(MutableCarPhysics car, TireCompound nextCompound) {
        boolean switchedToNewDry = nextCompound.isDry() && nextCompound != car.compound;
        car.compound = nextCompound;
        if (switchedToNewDry) {
            car.dryCompoundsUsed = Math.min(3, car.dryCompoundsUsed + 1);
        } else if (nextCompound.isDry() && car.dryCompoundsUsed == 0) {
            car.dryCompoundsUsed = 1;
        }
        car.tireWear = 0.0;
        car.lapsOnSet = 0;
        car.tirePressurePsi = 22.5;
        car.carcassTemp = 88.0;
        car.inPit = true;
        car.pitTicksRemaining = PIT_LANE_DURATION_TICKS;
        if ("PUNCTURE".equals(car.radioTag)) {
            car.radioTag = "NONE";
            car.radioTagTicksRemaining = 0;
        }
    }

    private TrackStatusSnapshot snapshotTrackStatusUnlocked() {
        return new TrackStatusSnapshot(trackFlag, pitOpen, trackWetness, lowGrip, "Silverstone");
    }

    private Map<String, Object> buildCanonicalTelemetryUnlocked(MutableCarPhysics car) {
        Map<String, Object> t = new LinkedHashMap<>(32);
        t.put("track.pit_open", pitOpen);
        t.put("track.flag", trackFlag);
        t.put("track.wetness", round2(clamp(trackWetness, 0.0, 100.0)));
        t.put("track.low_grip", lowGrip);

        t.put("fuel.kg", round2(Math.max(0.0, car.fuelKg)));
        t.put("fuel.burn_per_lap", car.fuelBurnPerLap);
        t.put("fuel.saving_active", car.fuelSavingActive);

        t.put("race.laps_left", Math.max(0, car.lapsLeft));
        t.put("race.is_wet_race", wetRace);
        t.put("race.gap_ahead", car.gapAhead);
        t.put("race.gap_behind", car.gapBehind);
        t.put("race.rejoin_traffic", car.rejoinTraffic);
        t.put("race.rival_just_pitted", car.rivalJustPitted);
        t.put("race.rival_in_traffic", car.rivalInTraffic);

        t.put("tire.wear", round2(clamp(car.tireWear, 0.0, 100.0)));
        t.put("tire.pressure_psi", round2(Math.max(0.0, car.tirePressurePsi)));
        t.put("tire.stint_cap", car.stintCap);
        t.put("tire.laps_on_set", car.lapsOnSet);
        t.put("tire.dry_compounds_used", car.dryCompoundsUsed);
        t.put("tire.compound", car.compound.name());
        t.put("tire.carcass_temp", round2(car.carcassTemp));

        t.put("ers.battery_pct", round2(clamp(car.ersBatteryPct, 0.0, 100.0)));

        t.put("radio.tag", car.radioTag);

        t.put("telemetry.sector_loss_sec", round2(car.sectorLossSec));
        t.put("telemetry.dry_line_formed", trackWetness <= 18.0);
        t.put("telemetry.lap_delta", round2(car.lapDelta));

        return Map.copyOf(t);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record CarProfile(
            String carId,
            String driverCode,
            TireCompound initialCompound,
            double initialProgress,
            double fuelBurnPerLap
    ) {
    }

    private static final class MutableCarPhysics {
        private final String carId;
        private final String driverCode;
        private final double fuelBurnPerLap;
        private int lap = 1;
        private int lapsLeft = SILVERSTONE_TOTAL_LAPS - 1;
        private double trackProgress;
        private boolean inPit = false;
        private int pitTicksRemaining = 0;

        private TireCompound compound;
        private double tireWear = 8.0;
        private double tirePressurePsi = 22.4;
        private int stintCap = 0;
        private int lapsOnSet = 1;
        private int dryCompoundsUsed = 1;
        private double carcassTemp = 94.0;

        private double fuelKg = 92.0;
        private boolean fuelSavingActive = false;
        private double ersBatteryPct = 72.0;

        private double gapAhead = 3.2;
        private double gapBehind = 3.2;
        private boolean rejoinTraffic = false;
        private boolean rivalJustPitted = false;
        private boolean rivalInTraffic = false;

        private double sectorLossSec = 0.1;
        private double lapDelta = 0.1;
        private String activeMode = "BALANCED";
        private String radioTag = "NONE";
        private int radioTagTicksRemaining = 0;
        private RadioInterpretation latestRadio =
                new RadioInterpretation("", "NONE", "FALLBACK", 0L);

        private MutableCarPhysics(CarProfile profile) {
            this.carId = profile.carId;
            this.driverCode = profile.driverCode;
            this.compound = profile.initialCompound;
            this.trackProgress = profile.initialProgress;
            this.fuelBurnPerLap = profile.fuelBurnPerLap;
        }
    }
}
