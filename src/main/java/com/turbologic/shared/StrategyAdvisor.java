package com.turbologic.shared;

import java.util.Map;

/**
 * Toggleable middle-hook AI contract that produces tactical strategy recommendations
 * and rationale prior to deterministic TurboDSL safety verification.
 */
public interface StrategyAdvisor {

    /**
     * Produces an advisory tactical strategy proposal for a specific car.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code carId} is non-null and non-blank.</li>
     *   <li>{@code telemetrySnapshot} is non-null and uses canonical dotted telemetry keys.</li>
     *   <li>{@code radioTag} is non-null (typically {@code "NONE"} or an extracted radio tag).</li>
     * </ul>
     *
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link AdvisorProposal} with non-negative latency.</li>
     *   <li>Proposals are strictly advisory and never bypass TurboDSL {@code SAFETY} vetoes.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param carId             unique identifier of the car being advised
     * @param telemetrySnapshot flat dotted telemetry snapshot for the car
     * @param radioTag          canonical driver radio tag for the current cycle
     * @return an immutable {@link AdvisorProposal} containing recommendation, rationale, and source metadata
     */
    AdvisorProposal advise(String carId, Map<String, Object> telemetrySnapshot, String radioTag);
}
