package com.turbologic.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Loads the canonical telemetry scenarios for the Track A tests. */
final class TelemetryFixtures {

    private static final Path SCENARIOS = Path.of("scenarios", "race_telemetry.json");

    private TelemetryFixtures() {
    }

    /** Returns a fresh, mutable, nested copy of the neutral baseline. */
    static Map<String, Object> baseline() {
        return asMap(load().get("baseline_car_state"));
    }

    /** Returns the 14 verification scenarios, each with id, lap, note, and overrides. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> scenarios() {
        return (List<Map<String, Object>>) load().get("lap_scenarios");
    }

    /** Returns the nested overrides of the scenario with the given id. */
    static Map<String, Object> overridesOf(String scenarioId) {
        return scenarios().stream()
                .filter(scenario -> scenario.get("id").equals(scenarioId))
                .map(scenario -> asMap(scenario.get("overrides")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No scenario " + scenarioId));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> load() {
        try {
            return new ObjectMapper().readValue(SCENARIOS.toFile(),
                    new TypeReference<Map<String, Object>>() { });
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + SCENARIOS, e);
        }
    }
}
