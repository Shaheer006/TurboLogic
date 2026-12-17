package com.turbologic.shared;

import java.util.Map;

/**
 * Start-hook AI contract that interprets unstructured driver radio messages into
 * canonical {@code radio.tag} tokens for downstream TurboDSL rule evaluation.
 */
public interface RadioInterpreter {

    /**
     * Interprets a raw driver radio transcript using current car telemetry as context.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code rawRadioText} is non-null.</li>
     *   <li>{@code telemetrySnapshot} is non-null and uses canonical dotted telemetry keys.</li>
     * </ul>
     *
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link RadioInterpretation} containing a canonical
     *       {@code extractedTag} (such as {@code "NONE"}, {@code "PUNCTURE"}, {@code "RAIN_HEAVY"},
     *       or {@code "GRAINING"}), its provenance {@code source} ({@code "GEMINI"} or
     *       {@code "FALLBACK"}), and non-negative {@code latencyMs}.</li>
     *   <li>Automatically falls back to deterministic local classification if remote inference
     *       is unavailable; never blocks indefinitely or mutates {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param rawRadioText      raw driver radio message text
     * @param telemetrySnapshot flat dotted telemetry snapshot providing situational context
     * @return an immutable {@link RadioInterpretation} with the extracted radio tag and metadata
     */
    RadioInterpretation interpret(String rawRadioText, Map<String, Object> telemetrySnapshot);
}
