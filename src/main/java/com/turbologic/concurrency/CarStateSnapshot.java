package com.turbologic.concurrency;

import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioInterpretation;
import com.turbologic.strategy.PitWindowPlan;

import java.util.Map;
import java.util.Objects;

/**
 * Immutable snapshot representing a single car's latest perceived telemetry, AI reasoning,
 * TurboDSL verification report, and recursive pit-window projection.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code carId} and {@code driverCode} are non-null and non-blank.</li>
 *   <li>{@code lap >= 1}, {@code 0.0 <= trackProgress <= 1.0} (finite), and {@code updatedAtEpochMs >= 0}.</li>
 *   <li>{@code telemetry}, {@code latestReport}, {@code latestAdvisor}, {@code latestRadio},
 *       and {@code recursivePlan} are non-null.</li>
 *   <li>Any present mandatory physical telemetry fields obey TurboLogic's 4 physical bounds:
 *       {@code 0.0 <= tire.wear <= 100.0}, {@code tire.pressure_psi >= 0.0},
 *       {@code fuel.kg >= 0.0}, and {@code 0.0 <= ers.battery_pct <= 100.0}.</li>
 * </ul>
 * <p><b>Postconditions:</b> {@code telemetry} is defensively copied via {@link Map#copyOf(Map)},
 * guaranteeing complete immutability and zero representation exposure.
 *
 * @param carId            unique car identifier (e.g., {@code "CAR-01"})
 * @param driverCode       3-letter FIA driver code (e.g., {@code "VER"})
 * @param lap              current 1-based race lap number
 * @param trackProgress    normalized position along the circuit spline in {@code [0.0, 1.0]}
 * @param inPit            {@code true} while the car is traversing the pit lane
 * @param telemetry        immutable flat dotted telemetry map (canonical 26 keys)
 * @param latestReport     immutable TurboDSL evaluation report for this cycle
 * @param latestAdvisor    immutable optional middle-hook strategy advisor proposal
 * @param latestRadio      immutable start-hook driver radio interpretation
 * @param recursivePlan    immutable multi-lap recursive pit-window projection
 * @param updatedAtEpochMs epoch timestamp in milliseconds when this snapshot was produced
 */
public record CarStateSnapshot(
        String carId,
        String driverCode,
        int lap,
        double trackProgress,
        boolean inPit,
        Map<String, Object> telemetry,
        EvaluationReport latestReport,
        AdvisorProposal latestAdvisor,
        RadioInterpretation latestRadio,
        PitWindowPlan recursivePlan,
        long updatedAtEpochMs
) {
    /**
     * Compact constructor enforcing non-null contracts, physical telemetry bounds, and defensive copying.
     *
     * <p><b>Preconditions:</b> All parameters satisfy the bounds documented on {@link CarStateSnapshot}.
     * <p><b>Postconditions:</b> {@code telemetry} is an unmodifiable defensive copy with no null keys or values.
     *
     * @throws NullPointerException     if any required reference parameter or map key/value is null
     * @throws IllegalArgumentException if any string is blank or any numeric/physical bound is violated
     */
    public CarStateSnapshot {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(driverCode, "driverCode must not be null");
        Objects.requireNonNull(telemetry, "telemetry must not be null");
        Objects.requireNonNull(latestReport, "latestReport must not be null");
        Objects.requireNonNull(latestAdvisor, "latestAdvisor must not be null");
        Objects.requireNonNull(latestRadio, "latestRadio must not be null");
        Objects.requireNonNull(recursivePlan, "recursivePlan must not be null");

        if (carId.isBlank()) {
            throw new IllegalArgumentException("carId must not be blank");
        }
        if (driverCode.isBlank()) {
            throw new IllegalArgumentException("driverCode must not be blank");
        }
        if (lap < 1) {
            throw new IllegalArgumentException("lap must be >= 1, got: " + lap);
        }
        if (!Double.isFinite(trackProgress) || trackProgress < 0.0 || trackProgress > 1.0) {
            throw new IllegalArgumentException("trackProgress must be finite in [0.0, 1.0], got: " + trackProgress);
        }
        if (updatedAtEpochMs < 0L) {
            throw new IllegalArgumentException("updatedAtEpochMs must be >= 0, got: " + updatedAtEpochMs);
        }

        telemetry = Map.copyOf(telemetry);
        validatePhysicalBoundsIfPresent(telemetry);
    }

    private static void validatePhysicalBoundsIfPresent(Map<String, Object> map) {
        checkBoundedDouble(map, "tire.wear", 0.0, 100.0);
        checkMinDouble(map, "tire.pressure_psi", 0.0);
        checkMinDouble(map, "fuel.kg", 0.0);
        checkBoundedDouble(map, "ers.battery_pct", 0.0, 100.0);
    }

    private static void checkBoundedDouble(Map<String, Object> map, String key, double min, double max) {
        Object raw = map.get(key);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Number num)) {
            throw new IllegalArgumentException("Expected numeric value for " + key + ", got: " + raw);
        }
        double value = num.doubleValue();
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(
                    key + " must be finite in [" + min + ", " + max + "], got: " + value);
        }
    }

    private static void checkMinDouble(Map<String, Object> map, String key, double min) {
        Object raw = map.get(key);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Number num)) {
            throw new IllegalArgumentException("Expected numeric value for " + key + ", got: " + raw);
        }
        double value = num.doubleValue();
        if (!Double.isFinite(value) || value < min) {
            throw new IllegalArgumentException(key + " must be finite and >= " + min + ", got: " + value);
        }
    }
}
