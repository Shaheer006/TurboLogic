package com.turbologic.shared;

import java.util.List;
import java.util.Objects;

/**
 * Immutable DTO representing a single executed action produced by a matched TurboDSL rule.
 *
 * <p>Canonical {@code actionType} values are {@code VETO}, {@code ENFORCE}, {@code PROPOSE_PIT},
 * {@code HOLD_POSITION}, {@code SET_MODE}, and {@code RADIO}.
 *
 * <p><b>Preconditions:</b> {@code ruleName}, {@code ruleType}, {@code actionType}, and
 * {@code arguments} (along with every element in {@code arguments}) must be non-null.
 * <p><b>Postconditions:</b> {@code arguments} is defensively copied into an unmodifiable list
 * via {@link List#copyOf(java.util.Collection)}, preventing representation exposure.
 *
 * @param ruleName   name of the TurboDSL rule that produced this action
 * @param ruleType   rule category ({@code "SAFETY"} or {@code "STRATEGY"})
 * @param priority   integer priority declared by the rule
 * @param actionType canonical action identifier ({@code VETO}, {@code ENFORCE}, {@code PROPOSE_PIT},
 *                   {@code HOLD_POSITION}, {@code SET_MODE}, or {@code RADIO})
 * @param arguments  ordered stringified arguments passed to the action
 */
public record ActionRecord(
        String ruleName,
        String ruleType,
        int priority,
        String actionType,
        List<String> arguments
) {
    /**
     * Compact constructor enforcing non-null fields and defensive copying of {@code arguments}.
     *
     * <p><b>Preconditions:</b> All reference parameters and elements of {@code arguments} are non-null.
     * <p><b>Postconditions:</b> {@code arguments} is an unmodifiable defensive copy.
     *
     * @throws NullPointerException if any reference parameter or list element is null
     */
    public ActionRecord {
        Objects.requireNonNull(ruleName, "ruleName must not be null");
        Objects.requireNonNull(ruleType, "ruleType must not be null");
        Objects.requireNonNull(actionType, "actionType must not be null");
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments must not be null"));
    }
}
