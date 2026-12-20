package com.turbologic.strategy;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable lap-level vehicle and race state evaluated by {@link RecursivePitPlanner}.
 *
 * <p>Captures the exact subset of the canonical 26-field TurboLogic telemetry schema
 * needed to project multi-lap tyre degradation, mandatory stint caps, fuel burn against
 * the 1.2 kg FIA sample reserve, and two-compound dry-race compliance.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code currentLap >= 1}, {@code lapsRemaining >= 0}, {@code lapsOnSet >= 0},
 *       {@code stintCap >= 0}, and {@code dryCompoundsUsed >= 0}.</li>
 *   <li>{@code compound != null}.</li>
 *   <li>{@code 0.0 <= tireWearPct <= 100.0}, {@code fuelKg >= 0.0}, {@code fuelBurnPerLap > 0.0},
 *       and {@code pitLossSeconds >= 0.0}, with all floating-point values finite.</li>
 * </ul>
 * <p><b>Postconditions:</b> Produces a completely immutable state value guaranteed to obey
 * TurboLogic physical bounds.
 *
 * @param currentLap       current 1-based race lap number
 * @param lapsRemaining    number of laps left in the race ({@code race.laps_left})
 * @param compound         currently fitted tyre compound ({@code tire.compound})
 * @param tireWearPct      current tyre wear percentage in {@code [0.0, 100.0]} ({@code tire.wear})
 * @param lapsOnSet        completed laps on the current tyre set ({@code tire.laps_on_set})
 * @param stintCap         mandatory maximum laps per stint ({@code tire.stint_cap}); {@code 0} means uncapped
 * @param fuelKg           remaining onboard fuel in kilograms ({@code fuel.kg})
 * @param fuelBurnPerLap   nominal fuel burn per lap in kilograms ({@code fuel.burn_per_lap})
 * @param wetRace          whether race control declared a wet race ({@code race.is_wet_race})
 * @param dryCompoundsUsed count of distinct dry slick compounds used so far ({@code tire.dry_compounds_used})
 * @param pitLaneOpen      whether the pit lane is currently open ({@code track.pit_open})
 * @param pitLossSeconds   estimated time loss in seconds for a pit stop under current track flag
 */
public record PitWindowState(
        int currentLap,
        int lapsRemaining,
        TireCompound compound,
        double tireWearPct,
        int lapsOnSet,
        int stintCap,
        double fuelKg,
        double fuelBurnPerLap,
        boolean wetRace,
        int dryCompoundsUsed,
        boolean pitLaneOpen,
        double pitLossSeconds
) {
    /** FIA 1.0 L post-race sample reserve margin in kilograms (matches {@code FuelSampleReserveInvariant}). */
    public static final double FIA_FUEL_RESERVE_KG = 1.2;

    /** Standard Silverstone green-flag pit lane loss in seconds. */
    public static final double GREEN_FLAG_PIT_LOSS_SEC = 21.0;

    /** Virtual Safety Car reduced pit lane loss in seconds. */
    public static final double VSC_PIT_LOSS_SEC = 13.5;

    /** Full Safety Car reduced pit lane loss in seconds. */
    public static final double SC_PIT_LOSS_SEC = 11.0;

    /** Red flag suspension allows tyre changes in pit lane with zero racing-lap time loss. */
    public static final double RED_FLAG_PIT_LOSS_SEC = 0.0;

    /**
     * Compact constructor enforcing physical bounds and non-null preconditions.
     *
     * <p><b>Preconditions:</b> All parameters satisfy the physical and regulatory bounds
     * documented on {@link PitWindowState}.
     * <p><b>Postconditions:</b> All record components hold validated, finite, immutable values.
     *
     * @throws NullPointerException     if {@code compound} is null
     * @throws IllegalArgumentException if any numeric parameter is NaN, infinite, or outside its valid domain
     */
    public PitWindowState {
        Objects.requireNonNull(compound, "compound must not be null");
        if (currentLap < 1) {
            throw new IllegalArgumentException("currentLap must be >= 1, got: " + currentLap);
        }
        if (lapsRemaining < 0) {
            throw new IllegalArgumentException("lapsRemaining must be >= 0, got: " + lapsRemaining);
        }
        if (!Double.isFinite(tireWearPct) || tireWearPct < 0.0 || tireWearPct > 100.0) {
            throw new IllegalArgumentException("tireWearPct must be finite in [0.0, 100.0], got: " + tireWearPct);
        }
        if (lapsOnSet < 0) {
            throw new IllegalArgumentException("lapsOnSet must be >= 0, got: " + lapsOnSet);
        }
        if (stintCap < 0) {
            throw new IllegalArgumentException("stintCap must be >= 0, got: " + stintCap);
        }
        if (!Double.isFinite(fuelKg) || fuelKg < 0.0) {
            throw new IllegalArgumentException("fuelKg must be finite and >= 0.0, got: " + fuelKg);
        }
        if (!Double.isFinite(fuelBurnPerLap) || fuelBurnPerLap <= 0.0) {
            throw new IllegalArgumentException("fuelBurnPerLap must be finite and > 0.0, got: " + fuelBurnPerLap);
        }
        if (dryCompoundsUsed < 0) {
            throw new IllegalArgumentException("dryCompoundsUsed must be >= 0, got: " + dryCompoundsUsed);
        }
        if (!Double.isFinite(pitLossSeconds) || pitLossSeconds < 0.0) {
            throw new IllegalArgumentException("pitLossSeconds must be finite and >= 0.0, got: " + pitLossSeconds);
        }
    }

    /**
     * Reports whether the car still needs to fit a second distinct dry slick compound
     * to satisfy the FIA two-compound regulation.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} if and only if {@code !wetRace && dryCompoundsUsed < 2}.
     *
     * @return {@code true} when a second dry compound is still required
     */
    public boolean requiresSecondDryCompound() {
        return !wetRace && dryCompoundsUsed < 2;
    }

    /**
     * Reports whether nominal fuel burn would breach the 1.2 kg FIA post-race sample reserve
     * over the remaining race distance.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} if and only if
     * {@code fuelKg < (lapsRemaining * fuelBurnPerLap) + FIA_FUEL_RESERVE_KG}.
     *
     * @return {@code true} when lift-and-coast fuel saving is required
     */
    public boolean needsFuelSaving() {
        return fuelKg < (lapsRemaining * fuelBurnPerLap) + FIA_FUEL_RESERVE_KG;
    }

    /**
     * Reports whether the car is at or past the Pirelli mandatory stint cap threshold
     * ({@code stintCap > 0 && lapsOnSet >= stintCap - 1}).
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns {@code true} if and only if a mandatory stint cap is active
     * and completing the current lap reaches or exceeds {@code stintCap}.
     *
     * @return {@code true} when the car must box to respect the stint cap
     */
    public boolean atStintCapLimit() {
        return stintCap > 0 && lapsOnSet >= stintCap - 1;
    }

    /**
     * Constructs an immutable {@code PitWindowState} from a canonical flat dotted telemetry snapshot.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code currentLap >= 1}.</li>
     *   <li>{@code telemetrySnapshot} is non-null and contains valid values for the canonical keys:
     *       {@code race.laps_left}, {@code tire.compound}, {@code tire.wear}, {@code tire.laps_on_set},
     *       {@code tire.stint_cap}, {@code fuel.kg}, {@code fuel.burn_per_lap}, {@code race.is_wet_race},
     *       {@code tire.dry_compounds_used}, {@code track.pit_open}, and {@code track.flag}.</li>
     * </ul>
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a valid immutable {@code PitWindowState} reflecting the snapshot.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param currentLap        current 1-based race lap number
     * @param telemetrySnapshot flat dotted telemetry map following the canonical 26-field schema
     * @return an immutable {@code PitWindowState}
     * @throws NullPointerException     if {@code telemetrySnapshot} is null
     * @throws IllegalArgumentException if any required key is missing, has an incompatible type,
     *                                  or violates physical bounds
     */
    public static PitWindowState fromTelemetrySnapshot(int currentLap, Map<String, Object> telemetrySnapshot) {
        Objects.requireNonNull(telemetrySnapshot, "telemetrySnapshot must not be null");

        int lapsRemaining = requireInt(telemetrySnapshot, "race.laps_left");
        TireCompound compound = TireCompound.fromTelemetryValue(requireString(telemetrySnapshot, "tire.compound"));
        double tireWearPct = requireDouble(telemetrySnapshot, "tire.wear");
        int lapsOnSet = requireInt(telemetrySnapshot, "tire.laps_on_set");
        int stintCap = requireInt(telemetrySnapshot, "tire.stint_cap");
        double fuelKg = requireDouble(telemetrySnapshot, "fuel.kg");
        double fuelBurnPerLap = requireDouble(telemetrySnapshot, "fuel.burn_per_lap");
        boolean wetRace = requireBoolean(telemetrySnapshot, "race.is_wet_race");
        int dryCompoundsUsed = requireInt(telemetrySnapshot, "tire.dry_compounds_used");
        boolean pitLaneOpen = requireBoolean(telemetrySnapshot, "track.pit_open");
        double pitLossSeconds = pitLossForFlag(requireString(telemetrySnapshot, "track.flag"));

        return new PitWindowState(
                currentLap,
                lapsRemaining,
                compound,
                tireWearPct,
                lapsOnSet,
                stintCap,
                fuelKg,
                fuelBurnPerLap,
                wetRace,
                dryCompoundsUsed,
                pitLaneOpen,
                pitLossSeconds
        );
    }

    /**
     * Maps a canonical {@code track.flag} status to its estimated pit-stop time loss in seconds.
     *
     * <p><b>Preconditions:</b> {@code trackFlag} is non-null and one of {@code GREEN}, {@code VSC},
     * {@code SC}, or {@code RED} (case-insensitive).
     * <p><b>Postconditions:</b> Returns a finite non-negative pit loss in seconds.
     *
     * @param trackFlag canonical track status flag
     * @return estimated pit-stop loss in seconds
     * @throws NullPointerException     if {@code trackFlag} is null
     * @throws IllegalArgumentException if {@code trackFlag} is not a recognized flag value
     */
    public static double pitLossForFlag(String trackFlag) {
        Objects.requireNonNull(trackFlag, "track.flag must not be null");
        return switch (trackFlag.trim().toUpperCase(Locale.ROOT)) {
            case "GREEN" -> GREEN_FLAG_PIT_LOSS_SEC;
            case "VSC" -> VSC_PIT_LOSS_SEC;
            case "SC" -> SC_PIT_LOSS_SEC;
            case "RED" -> RED_FLAG_PIT_LOSS_SEC;
            default -> throw new IllegalArgumentException("Unsupported track.flag value: " + trackFlag);
        };
    }

    private static int requireInt(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            double asDouble = number.doubleValue();
            if (!Double.isFinite(asDouble) || Math.rint(asDouble) != asDouble) {
                throw new IllegalArgumentException("Expected integer value for key '" + key + "', got: " + value);
            }
            return number.intValue();
        }
        throw new IllegalArgumentException("Missing or non-numeric telemetry key: " + key);
    }

    private static double requireDouble(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("Missing or non-numeric telemetry key: " + key);
    }

    private static boolean requireBoolean(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new IllegalArgumentException("Missing or non-boolean telemetry key: " + key);
    }

    private static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof String str) {
            return str;
        }
        throw new IllegalArgumentException("Missing or non-string telemetry key: " + key);
    }
}
