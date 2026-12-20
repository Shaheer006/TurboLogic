package com.turbologic.sim;

import com.turbologic.shared.TurboEvaluationException;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Canonical 26-field dotted telemetry schema and physical-invariant validator shared across
 * Track B's Silverstone simulator and {@link StubRuleEngine}.
 *
 * <p>Strictly enforces American spelling ({@code tire.*}, never {@code tyre.*}) and the four
 * mandatory physical bounds:
 * <ol>
 *   <li>{@code 0.0 <= tire.wear <= 100.0}</li>
 *   <li>{@code tire.pressure_psi >= 0.0}</li>
 *   <li>{@code fuel.kg >= 0.0}</li>
 *   <li>{@code 0.0 <= ers.battery_pct <= 100.0}</li>
 * </ol>
 */
public final class TelemetrySchema {

    /** Exact immutable set of the 26 canonical dotted telemetry keys. */
    public static final Set<String> CANONICAL_KEYS = Set.of(
            "track.pit_open",
            "track.flag",
            "track.wetness",
            "track.low_grip",
            "fuel.kg",
            "fuel.burn_per_lap",
            "fuel.saving_active",
            "race.laps_left",
            "race.is_wet_race",
            "race.gap_ahead",
            "race.gap_behind",
            "race.rejoin_traffic",
            "race.rival_just_pitted",
            "race.rival_in_traffic",
            "tire.wear",
            "tire.pressure_psi",
            "tire.stint_cap",
            "tire.laps_on_set",
            "tire.dry_compounds_used",
            "tire.compound",
            "tire.carcass_temp",
            "ers.battery_pct",
            "radio.tag",
            "telemetry.sector_loss_sec",
            "telemetry.dry_line_formed",
            "telemetry.lap_delta"
    );

    private static final Set<String> VALID_FLAGS = Set.of("GREEN", "VSC", "SC", "RED");
    private static final Set<String> VALID_COMPOUNDS = Set.of("SOFT", "MEDIUM", "HARD", "INTERMEDIATE", "WET");

    private TelemetrySchema() {
        // Utility class
    }

    /**
     * Validates that {@code snapshot} contains all 26 canonical dotted keys with compatible types
     * and obeys all TurboLogic physical invariant bounds.
     *
     * <p><b>Preconditions:</b> {@code snapshot} is a flat dotted key-value telemetry map.
     * <p><b>Postconditions:</b> Returns normally if and only if all 26 keys are present, non-null,
     * validly typed, and within physical bounds; does not mutate {@code snapshot}.
     *
     * @param snapshot flat dotted telemetry map to validate
     * @throws IllegalArgumentException if {@code snapshot} is null or violates any physical bound or enum domain
     * @throws TurboEvaluationException if any of the 26 required telemetry keys is missing or null
     */
    public static void validateSnapshot(Map<String, Object> snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("telemetrySnapshot must not be null");
        }
        for (String key : CANONICAL_KEYS) {
            if (!snapshot.containsKey(key) || snapshot.get(key) == null) {
                throw new TurboEvaluationException("Missing required telemetry sensor path: " + key);
            }
        }

        // Track fields
        requireBoolean(snapshot, "track.pit_open");
        String flag = requireString(snapshot, "track.flag").trim().toUpperCase(Locale.ROOT);
        if (!VALID_FLAGS.contains(flag)) {
            throw new IllegalArgumentException("Invalid track.flag value: " + flag);
        }
        requireBoundedDouble(snapshot, "track.wetness", 0.0, 100.0);
        requireBoolean(snapshot, "track.low_grip");

        // Fuel fields (Physical Bound #3: fuel.kg >= 0.0)
        requireMinDouble(snapshot, "fuel.kg", 0.0);
        double burnPerLap = requireFiniteDouble(snapshot, "fuel.burn_per_lap");
        if (burnPerLap <= 0.0) {
            throw new IllegalArgumentException("fuel.burn_per_lap must be > 0.0, got: " + burnPerLap);
        }
        requireBoolean(snapshot, "fuel.saving_active");

        // Race fields
        requireMinInt(snapshot, "race.laps_left", 0);
        requireBoolean(snapshot, "race.is_wet_race");
        requireFiniteDouble(snapshot, "race.gap_ahead");
        requireFiniteDouble(snapshot, "race.gap_behind");
        requireBoolean(snapshot, "race.rejoin_traffic");
        requireBoolean(snapshot, "race.rival_just_pitted");
        requireBoolean(snapshot, "race.rival_in_traffic");

        // Tire fields (Physical Bounds #1 and #2)
        requireBoundedDouble(snapshot, "tire.wear", 0.0, 100.0);
        requireMinDouble(snapshot, "tire.pressure_psi", 0.0);
        requireMinInt(snapshot, "tire.stint_cap", 0);
        requireMinInt(snapshot, "tire.laps_on_set", 0);
        requireMinInt(snapshot, "tire.dry_compounds_used", 0);
        String compound = requireString(snapshot, "tire.compound").trim().toUpperCase(Locale.ROOT);
        if (!VALID_COMPOUNDS.contains(compound)) {
            throw new IllegalArgumentException("Invalid tire.compound value: " + compound);
        }
        requireFiniteDouble(snapshot, "tire.carcass_temp");

        // ERS field (Physical Bound #4)
        requireBoundedDouble(snapshot, "ers.battery_pct", 0.0, 100.0);

        // Radio & Telemetry fields
        String radioTag = requireString(snapshot, "radio.tag");
        if (radioTag.isBlank()) {
            throw new IllegalArgumentException("radio.tag must not be blank");
        }
        requireFiniteDouble(snapshot, "telemetry.sector_loss_sec");
        requireBoolean(snapshot, "telemetry.dry_line_formed");
        requireFiniteDouble(snapshot, "telemetry.lap_delta");
    }

    /**
     * Reads a finite numeric value from {@code snapshot} for {@code key}.
     *
     * <p><b>Preconditions:</b> {@code snapshot} contains a finite {@link Number} at {@code key}.
     * <p><b>Postconditions:</b> Returns the finite {@code double} value without mutating {@code snapshot}.
     *
     * @param snapshot flat dotted telemetry map
     * @param key      canonical telemetry key
     * @return finite {@code double} value
     * @throws IllegalArgumentException if the value is missing, non-numeric, or non-finite
     */
    public static double requireFiniteDouble(Map<String, Object> snapshot, String key) {
        Object raw = snapshot.get(key);
        if (!(raw instanceof Number num)) {
            throw new IllegalArgumentException("Expected numeric value for " + key + ", got: " + raw);
        }
        double value = num.doubleValue();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(key + " must be finite, got: " + value);
        }
        return value;
    }

    /**
     * Reads an integer value from {@code snapshot} for {@code key}.
     *
     * <p><b>Preconditions:</b> {@code snapshot} contains an integral {@link Number} at {@code key}.
     * <p><b>Postconditions:</b> Returns the {@code int} value without mutating {@code snapshot}.
     *
     * @param snapshot flat dotted telemetry map
     * @param key      canonical telemetry key
     * @return integral value
     * @throws IllegalArgumentException if the value is missing, non-numeric, or non-integral
     */
    public static int requireInt(Map<String, Object> snapshot, String key) {
        double value = requireFiniteDouble(snapshot, key);
        if (Math.rint(value) != value) {
            throw new IllegalArgumentException("Expected integer value for " + key + ", got: " + value);
        }
        return (int) value;
    }

    /**
     * Reads a boolean value from {@code snapshot} for {@code key}.
     *
     * <p><b>Preconditions:</b> {@code snapshot} contains a {@link Boolean} at {@code key}.
     * <p><b>Postconditions:</b> Returns the boolean value without mutating {@code snapshot}.
     *
     * @param snapshot flat dotted telemetry map
     * @param key      canonical telemetry key
     * @return boolean value
     * @throws IllegalArgumentException if the value is missing or not a {@link Boolean}
     */
    public static boolean requireBoolean(Map<String, Object> snapshot, String key) {
        Object raw = snapshot.get(key);
        if (raw instanceof Boolean bool) {
            return bool;
        }
        throw new IllegalArgumentException("Expected boolean value for " + key + ", got: " + raw);
    }

    /**
     * Reads a string value from {@code snapshot} for {@code key}.
     *
     * <p><b>Preconditions:</b> {@code snapshot} contains a non-null {@link String} at {@code key}.
     * <p><b>Postconditions:</b> Returns the string value without mutating {@code snapshot}.
     *
     * @param snapshot flat dotted telemetry map
     * @param key      canonical telemetry key
     * @return non-null string value
     * @throws IllegalArgumentException if the value is missing or not a {@link String}
     */
    public static String requireString(Map<String, Object> snapshot, String key) {
        Object raw = snapshot.get(key);
        if (raw instanceof String str) {
            return str;
        }
        throw new IllegalArgumentException("Expected String value for " + key + ", got: " + raw);
    }

    private static void requireBoundedDouble(Map<String, Object> snapshot, String key, double min, double max) {
        double value = requireFiniteDouble(snapshot, key);
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    key + " violates physical bound [" + min + ", " + max + "]: " + value);
        }
    }

    private static void requireMinDouble(Map<String, Object> snapshot, String key, double min) {
        double value = requireFiniteDouble(snapshot, key);
        if (value < min) {
            throw new IllegalArgumentException(key + " violates physical bound >= " + min + ": " + value);
        }
    }

    private static void requireMinInt(Map<String, Object> snapshot, String key, int min) {
        int value = requireInt(snapshot, key);
        if (value < min) {
            throw new IllegalArgumentException(key + " must be >= " + min + ", got: " + value);
        }
    }
}
