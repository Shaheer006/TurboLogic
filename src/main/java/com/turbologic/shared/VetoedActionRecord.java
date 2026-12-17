package com.turbologic.shared;

import java.util.List;
import java.util.Objects;

/**
 * Immutable DTO recording a {@code STRATEGY} action that was blocked by an active
 * {@code SAFETY} veto during rule evaluation.
 *
 * <p><b>Preconditions:</b> {@code ruleName}, {@code actionType}, {@code blockedByVeto},
 * and {@code arguments} (along with all elements in {@code arguments}) must be non-null.
 * <p><b>Postconditions:</b> {@code arguments} is defensively copied into an unmodifiable list
 * via {@link List#copyOf(java.util.Collection)}, preventing representation exposure.
 *
 * @param ruleName      name of the strategy rule whose action was blocked
 * @param actionType    canonical action identifier that was vetoed (for example, {@code PROPOSE_PIT} or {@code SET_MODE})
 * @param arguments     ordered arguments of the blocked action
 * @param blockedByVeto active safety veto identifier that caused the block (for example, {@code PIT_CALL}, {@code PUSH_MODE}, or {@code BOOST_MODE})
 */
public record VetoedActionRecord(
        String ruleName,
        String actionType,
        List<String> arguments,
        String blockedByVeto
) {
    /**
     * Compact constructor enforcing non-null fields and defensive copying of {@code arguments}.
     *
     * <p><b>Preconditions:</b> All parameters and elements of {@code arguments} are non-null.
     * <p><b>Postconditions:</b> {@code arguments} is an unmodifiable defensive copy.
     *
     * @throws NullPointerException if any parameter or list element is null
     */
    public VetoedActionRecord {
        Objects.requireNonNull(ruleName, "ruleName must not be null");
        Objects.requireNonNull(actionType, "actionType must not be null");
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments must not be null"));
        Objects.requireNonNull(blockedByVeto, "blockedByVeto must not be null");
    }
}
