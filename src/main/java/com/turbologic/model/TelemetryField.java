package com.turbologic.model;

import java.util.Set;

/**
 * The 26 canonical telemetry fields, each with its dotted path, value type, and legal range.
 *
 * <p>Package-private: clients use the dotted paths through {@link RaceStateContext}.
 */
enum TelemetryField {
    TRACK_PIT_OPEN("track.pit_open", Boolean.class),
    TRACK_FLAG("track.flag", Set.of("GREEN", "VSC", "SC", "RED")),
    TRACK_WETNESS("track.wetness", Double.class, 0.0, 100.0),
    TRACK_LOW_GRIP("track.low_grip", Boolean.class),

    FUEL_KG("fuel.kg", Double.class, 0.0, Double.MAX_VALUE),
    // MIN_VALUE is the smallest positive double, so this bound means "strictly greater than 0".
    FUEL_BURN_PER_LAP("fuel.burn_per_lap", Double.class, Double.MIN_VALUE, Double.MAX_VALUE),
    FUEL_SAVING_ACTIVE("fuel.saving_active", Boolean.class),

    RACE_LAPS_LEFT("race.laps_left", Integer.class, 0, Integer.MAX_VALUE),
    RACE_IS_WET_RACE("race.is_wet_race", Boolean.class),
    RACE_GAP_AHEAD("race.gap_ahead", Double.class),
    RACE_GAP_BEHIND("race.gap_behind", Double.class),
    RACE_REJOIN_TRAFFIC("race.rejoin_traffic", Boolean.class),
    RACE_RIVAL_JUST_PITTED("race.rival_just_pitted", Boolean.class),
    RACE_RIVAL_IN_TRAFFIC("race.rival_in_traffic", Boolean.class),

    TIRE_WEAR("tire.wear", Double.class, 0.0, 100.0),
    TIRE_PRESSURE_PSI("tire.pressure_psi", Double.class, 0.0, Double.MAX_VALUE),
    TIRE_STINT_CAP("tire.stint_cap", Integer.class, 0, Integer.MAX_VALUE),
    TIRE_LAPS_ON_SET("tire.laps_on_set", Integer.class, 0, Integer.MAX_VALUE),
    TIRE_DRY_COMPOUNDS_USED("tire.dry_compounds_used", Integer.class, 0, Integer.MAX_VALUE),
    TIRE_COMPOUND("tire.compound", Set.of("SOFT", "MEDIUM", "HARD", "INTERMEDIATE", "WET")),
    TIRE_CARCASS_TEMP("tire.carcass_temp", Double.class),

    ERS_BATTERY_PCT("ers.battery_pct", Double.class, 0.0, 100.0),

    // Radio tags are open-ended, so any non-null string is legal.
    RADIO_TAG("radio.tag", String.class),

    TELEMETRY_SECTOR_LOSS_SEC("telemetry.sector_loss_sec", Double.class),
    TELEMETRY_DRY_LINE_FORMED("telemetry.dry_line_formed", Boolean.class),
    TELEMETRY_LAP_DELTA("telemetry.lap_delta", Double.class);

    private final String path;
    private final Class<?> type;
    private final double min;
    private final double max;
    private final Set<String> allowed; // empty means "any string"

    TelemetryField(String path, Class<?> type) {
        this(path, type, -Double.MAX_VALUE, Double.MAX_VALUE, Set.of());
    }

    TelemetryField(String path, Class<?> type, double min, double max) {
        this(path, type, min, max, Set.of());
    }

    TelemetryField(String path, Set<String> allowed) {
        this(path, String.class, -Double.MAX_VALUE, Double.MAX_VALUE, allowed);
    }

    TelemetryField(String path, Class<?> type, double min, double max, Set<String> allowed) {
        this.path = path;
        this.type = type;
        this.min = min;
        this.max = max;
        this.allowed = allowed;
    }

    String path() {
        return path;
    }

    /**
     * Converts a raw value to this field's type (any number to Double, whole numbers to Integer).
     *
     * <p><b>Preconditions:</b> none; {@code raw} may be null or of any type.
     * <p><b>Postconditions:</b> the result satisfies {@link #accepts(Object)}.
     *
     * @param raw value supplied by the caller
     * @return the equivalent Boolean, String, Integer, or Double
     * @throws IllegalArgumentException if {@code raw} has the wrong type or is out of range
     */
    Object normalize(Object raw) {
        Object value = raw;
        if (raw instanceof Number number) {
            double asDouble = number.doubleValue();
            if (type == Double.class) {
                value = asDouble;
            } else if (type == Integer.class && asDouble == (int) asDouble) {
                value = (int) asDouble;
            }
        }
        if (!accepts(value)) {
            throw new IllegalArgumentException("Invalid value for " + path + ": " + raw
                    + " (expected " + describe() + ")");
        }
        return value;
    }

    /** Returns true if {@code value} already has this field's exact type and is in range. */
    boolean accepts(Object value) {
        if (!type.isInstance(value)) {
            return false; // also rejects null
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            return d >= min && d <= max; // false for NaN and infinities
        }
        return allowed.isEmpty() || allowed.contains(value);
    }

    private String describe() {
        if (!allowed.isEmpty()) {
            return "one of " + allowed;
        }
        if (type == Double.class || type == Integer.class) {
            return "finite " + type.getSimpleName() + " in [" + min + ", " + max + "]";
        }
        return "non-null " + type.getSimpleName();
    }
}
