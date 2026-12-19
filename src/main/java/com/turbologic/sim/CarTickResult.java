package com.turbologic.sim;

import com.turbologic.concurrency.TrackStatusSnapshot;
import com.turbologic.shared.RadioInterpretation;

import java.util.Map;
import java.util.Objects;

/**
 * Immutable output produced by one simulation tick of {@link SilverstoneTelemetrySimulator}
 * for a single car.
 *
 * <p><b>Preconditions:</b>
 * <ul>
 *   <li>{@code carId} and {@code driverCode} are non-null and non-blank.</li>
 *   <li>{@code lap >= 1} and {@code 0.0 <= trackProgress <= 1.0} (finite).</li>
 *   <li>{@code telemetrySnapshot}, {@code trackStatus}, and {@code latestRadio} are non-null,
 *       and {@code telemetrySnapshot} satisfies {@link TelemetrySchema#validateSnapshot(Map)}.</li>
 * </ul>
 * <p><b>Postconditions:</b> {@code telemetrySnapshot} is defensively copied via {@link Map#copyOf(Map)}.
 *
 * @param carId             unique identifier of the car (e.g., {@code "CAR-01"})
 * @param driverCode        3-letter FIA driver code (e.g., {@code "VER"})
 * @param lap               current 1-based race lap number
 * @param trackProgress     normalized circuit position in {@code [0.0, 1.0]}
 * @param inPit             {@code true} while the car is traversing the pit lane
 * @param lapCompleted      {@code true} if the car crossed the Silverstone start/finish line on this tick
 * @param telemetrySnapshot immutable canonical 26-field flat telemetry snapshot
 * @param trackStatus       immutable global Silverstone track status at this tick
 * @param latestRadio       latest driver radio interpretation active for this car
 */
public record CarTickResult(
        String carId,
        String driverCode,
        int lap,
        double trackProgress,
        boolean inPit,
        boolean lapCompleted,
        Map<String, Object> telemetrySnapshot,
        TrackStatusSnapshot trackStatus,
        RadioInterpretation latestRadio
) {
    /**
     * Compact constructor enforcing defensive copying and schema invariants.
     *
     * <p><b>Preconditions:</b> All parameters satisfy the bounds documented on {@link CarTickResult}.
     * <p><b>Postconditions:</b> {@code telemetrySnapshot} is an unmodifiable defensive copy passing
     * {@link TelemetrySchema#validateSnapshot(Map)}.
     *
     * @throws NullPointerException     if any required reference parameter is null
     * @throws IllegalArgumentException if any string is blank, numeric bound is violated,
     *                                  or telemetry violates physical invariants
     */
    public CarTickResult {
        Objects.requireNonNull(carId, "carId must not be null");
        Objects.requireNonNull(driverCode, "driverCode must not be null");
        Objects.requireNonNull(telemetrySnapshot, "telemetrySnapshot must not be null");
        Objects.requireNonNull(trackStatus, "trackStatus must not be null");
        Objects.requireNonNull(latestRadio, "latestRadio must not be null");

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

        telemetrySnapshot = Map.copyOf(telemetrySnapshot);
        TelemetrySchema.validateSnapshot(telemetrySnapshot);
    }
}
