package com.turbologic.model;

import com.turbologic.shared.TurboEvaluationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable snapshot of the 26 canonical telemetry fields for one car on one lap.
 *
 * <p>Values are read by dotted path, for example {@code get("tire.wear")}.
 */
public final class RaceStateContext {

    // Abstraction Function (AF):
    //   AF(fields) = the telemetry and radio state of one Formula 1 car on one lap, where
    //   fields.get(p) is the reading of the sensor with dotted path p.
    // Representation Invariant (RI):
    //   - fields != null, with no null keys or values
    //   - fields has exactly the 26 canonical paths, each holding its declared type
    //   - 0.0 <= tire.wear <= 100.0, tire.pressure_psi >= 0.0, fuel.kg >= 0.0,
    //     0.0 <= ers.battery_pct <= 100.0
    //   - every other field is within the range declared in TelemetryField
    // Safety from Rep Exposure:
    //   - fields is private, final, and an unmodifiable wrapper around a map created here
    //   - caller maps (including nested ones) are copied and never stored
    //   - every value is an immutable Boolean, String, Integer, or Double

    private final Map<String, Object> fields;

    private RaceStateContext(Map<String, Object> freshFields) {
        this.fields = Collections.unmodifiableMap(freshFields);
        assert checkRep();
    }

    /**
     * Creates a snapshot from a flat dotted map, a nested map, or a mix of both.
     *
     * <p><b>Preconditions:</b> {@code source} supplies all 26 canonical fields with legal values.
     * Keys outside the canonical 26 are ignored.
     * <p><b>Postconditions:</b> the result holds exactly the 26 canonical fields; {@code source}
     * is not modified, and later changes to it do not affect the result.
     *
     * @param source telemetry values, such as {@code "tire.wear" -> 65.0} or
     *               {@code "tire" -> {"wear" -> 65.0}}
     * @return an immutable snapshot of {@code source}
     * @throws IllegalArgumentException if {@code source} is null, has a non-string key, supplies a
     *                                  path twice, or has a value of the wrong type or out of range
     * @throws TurboEvaluationException if any canonical field is missing
     */
    public static RaceStateContext fromMap(Map<String, ?> source) {
        Map<String, Object> flat = flatten(source);
        Map<String, Object> normalized = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (TelemetryField field : TelemetryField.values()) {
            if (flat.containsKey(field.path())) {
                normalized.put(field.path(), field.normalize(flat.get(field.path())));
            } else {
                missing.add(field.path());
            }
        }
        if (!missing.isEmpty()) {
            throw new TurboEvaluationException("Missing telemetry fields: " + missing);
        }
        return new RaceStateContext(normalized);
    }

    /**
     * Returns a new snapshot equal to this one except for the given fields.
     *
     * <p><b>Preconditions:</b> {@code overrides} is a flat or nested map using only canonical paths.
     * <p><b>Postconditions:</b> overridden fields have their new values, all others are unchanged,
     * and neither this snapshot nor {@code overrides} is modified.
     *
     * @param overrides the fields to replace; may be empty
     * @return a new immutable snapshot
     * @throws IllegalArgumentException if {@code overrides} is null, contains an unknown path, or
     *                                  has a value of the wrong type or out of range
     */
    public RaceStateContext withOverrides(Map<String, ?> overrides) {
        assert checkRep();
        Map<String, Object> merged = new LinkedHashMap<>(fields);
        flatten(overrides).forEach((path, value) -> {
            // An unknown path here is almost certainly a typo that would otherwise do nothing.
            if (!merged.containsKey(path)) {
                throw new IllegalArgumentException("Unknown telemetry field: " + path);
            }
            merged.put(path, value);
        });
        RaceStateContext result = fromMap(merged);
        assert checkRep();
        return result;
    }

    /**
     * Tells whether a dotted path names one of the 26 canonical fields.
     *
     * <p><b>Preconditions:</b> none; {@code path} may be null.
     * <p><b>Postconditions:</b> if the result is true, {@link #get(String)} succeeds for
     * {@code path} on every snapshot.
     *
     * @param path dotted field path, such as {@code "tire.wear"}
     * @return whether {@code path} is canonical
     */
    public static boolean isKnownField(String path) {
        for (TelemetryField field : TelemetryField.values()) {
            if (field.path().equals(path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Looks up one telemetry value by its dotted path.
     *
     * <p><b>Preconditions:</b> {@code path} is one of the 26 canonical paths.
     * <p><b>Postconditions:</b> returns a non-null Boolean, String, Integer, or Double.
     *
     * @param path dotted field path, such as {@code "tire.wear"}
     * @return the value of that field
     * @throws TurboEvaluationException if {@code path} is null or not a canonical path
     */
    public Object get(String path) {
        assert checkRep();
        Object value = fields.get(path);
        if (value == null) {
            throw new TurboEvaluationException("Unknown telemetry field: " + path);
        }
        assert checkRep();
        return value;
    }

    /**
     * Returns all 26 fields as a flat dotted map.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the returned map is unmodifiable.
     *
     * @return an unmodifiable view keyed by dotted path
     */
    public Map<String, Object> asMap() {
        assert checkRep();
        Map<String, Object> result = fields;
        assert checkRep();
        return result;
    }

    /**
     * Compares two snapshots by value.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> returns true iff {@code other} is a snapshot with equal fields.
     *
     * @param other object to compare with
     * @return whether the two are equal
     */
    @Override
    public boolean equals(Object other) {
        assert checkRep();
        boolean result = other instanceof RaceStateContext that && fields.equals(that.fields);
        assert checkRep();
        return result;
    }

    /**
     * Returns a hash code consistent with {@link #equals(Object)}.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> equal snapshots have equal hash codes.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        assert checkRep();
        int result = fields.hashCode();
        assert checkRep();
        return result;
    }

    /**
     * Returns a readable listing of every field.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> returns a non-null string.
     *
     * @return text form of this snapshot
     */
    @Override
    public String toString() {
        assert checkRep();
        String result = "RaceStateContext" + fields;
        assert checkRep();
        return result;
    }

    private boolean checkRep() {
        if (fields == null || fields.size() != TelemetryField.values().length) {
            return false;
        }
        for (TelemetryField field : TelemetryField.values()) {
            if (!field.accepts(fields.get(field.path()))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> flatten(Map<?, ?> source) {
        if (source == null) {
            throw new IllegalArgumentException("telemetry map must not be null");
        }
        Map<String, Object> flat = new LinkedHashMap<>();
        flattenInto("", source, flat);
        return flat;
    }

    private static void flattenInto(String prefix, Map<?, ?> source, Map<String, Object> flat) {
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("telemetry keys must be strings: " + entry.getKey());
            }
            String path = prefix + key;
            if (entry.getValue() instanceof Map<?, ?> nested) {
                flattenInto(path + ".", nested, flat);
            } else if (flat.containsKey(path)) {
                throw new IllegalArgumentException("Telemetry field supplied twice: " + path);
            } else {
                flat.put(path, entry.getValue());
            }
        }
    }
}
