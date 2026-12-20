package com.turbologic.api;

import com.turbologic.concurrency.CarStateSnapshot;
import com.turbologic.concurrency.GridFrameSnapshot;
import com.turbologic.concurrency.RaceEventRecord;
import com.turbologic.concurrency.TrackStatusSnapshot;

import java.util.List;
import java.util.Objects;

/**
 * Immutable JSON request and response DTO records used by {@link PitWallServer}'s
 * REST endpoints and WebSocket/SSE telemetry streams.
 */
public final class ApiDtos {

    private ApiDtos() {
        // Namespace for API DTO records
    }

    /**
     * Request payload for {@code POST /api/radio}.
     *
     * @param carId   target car identifier (e.g., {@code "CAR-01"})
     * @param rawText unstructured driver radio transcript
     */
    public record RadioRequest(String carId, String rawText) {
    }

    /**
     * Request payload for {@code POST /api/scenario}.
     *
     * @param action scenario command ({@code TOGGLE_RAIN}, {@code SAFETY_CAR}, {@code CLOSE_PIT},
     *               {@code FUEL_CRITICAL}, {@code PUNCTURE}, {@code PLAY_PAUSE}, {@code SET_CARS})
     * @param carId  optional target car identifier for per-car scenarios
     * @param value  optional scalar parameter (e.g., desired car count for {@code SET_CARS})
     */
    public record ScenarioRequest(String action, String carId, Object value) {
    }

    /**
     * Request payload for {@code POST /api/advisor/toggle}.
     *
     * @param enabled {@code true} to plug in the middle {@code StrategyAdvisor}; {@code false} to unplug it
     */
    public record AdvisorToggleRequest(Boolean enabled) {
    }

    /**
     * Request payload for {@code POST /api/rules/reload}.
     *
     * @param sourceText full TurboDSL ruleset source text to compile and hot-swap
     */
    public record RulesReloadRequest(String sourceText) {
    }

    /**
     * Response payload for {@code GET /api/rules}.
     *
     * @param sourceText      currently active TurboDSL source text
     * @param loadedRuleCount number of rules currently loaded in the active engine
     */
    public record RulesResponse(String sourceText, int loadedRuleCount) {
        public RulesResponse {
            Objects.requireNonNull(sourceText, "sourceText must not be null");
            if (loadedRuleCount < 0) {
                throw new IllegalArgumentException("loadedRuleCount must be >= 0, got: " + loadedRuleCount);
            }
        }
    }

    /**
     * Response payload for {@code POST /api/advisor/toggle}.
     *
     * @param middleAdvisorEnabled resulting enabled state after toggle
     */
    public record AdvisorToggleResponse(boolean middleAdvisorEnabled) {
    }

    /**
     * Structured JSON error payload returned on HTTP 400/404/500 responses.
     *
     * @param error concise error message
     */
    public record ApiError(String error) {
        public ApiError {
            Objects.requireNonNull(error, "error must not be null");
        }
    }

    /**
     * Live Pit-Wall telemetry frame pushed over {@code WS /ws/telemetry}, {@code GET /api/stream},
     * and {@code GET /api/state}.
     *
     * @param trackStatus          current Silverstone track conditions
     * @param cars                 ordered immutable snapshots of active cars
     * @param recentEvents         bounded chronological race-control events
     * @param middleAdvisorEnabled whether the optional middle strategy advisor is enabled
     * @param activeWorkerThreads  diagnostic list of worker thread names/states
     * @param paused               whether simulation progression is paused
     */
    public record LiveFramePayload(
            TrackStatusSnapshot trackStatus,
            List<CarStateSnapshot> cars,
            List<RaceEventRecord> recentEvents,
            boolean middleAdvisorEnabled,
            List<String> activeWorkerThreads,
            boolean paused,
            double speedMultiplier
    ) {
        /**
         * Wraps an atomic {@link GridFrameSnapshot}, pause flag, and playback speed into a streamable JSON frame.
         *
         * <p><b>Preconditions:</b> {@code frame != null}.
         * <p><b>Postconditions:</b> Returns an immutable {@code LiveFramePayload}.
         *
         * @param frame           atomic grid snapshot captured from {@link com.turbologic.concurrency.RaceControlStore}
         * @param paused          current simulator pause state
         * @param speedMultiplier active playback speed multiplier
         * @return immutable {@code LiveFramePayload}
         * @throws NullPointerException if {@code frame} is null
         */
        public static LiveFramePayload fromGridFrame(
                GridFrameSnapshot frame, boolean paused, double speedMultiplier) {
            Objects.requireNonNull(frame, "frame must not be null");
            return new LiveFramePayload(
                    frame.trackStatus(),
                    frame.cars(),
                    frame.recentEvents(),
                    frame.middleAdvisorEnabled(),
                    frame.activeWorkerThreads(),
                    paused,
                    speedMultiplier
            );
        }
    }
}
