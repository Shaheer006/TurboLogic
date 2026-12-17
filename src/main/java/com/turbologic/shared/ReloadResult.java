package com.turbologic.shared;

import java.util.List;
import java.util.Objects;

/**
 * Immutable result returned by {@link RuleEngine#reloadRules(String)} after attempting
 * to compile and hot-swap a TurboDSL ruleset.
 *
 * <p><b>Preconditions:</b> {@code loadedRuleCount >= 0}, and {@code errors} (along with
 * every element in {@code errors}) must be non-null.
 * <p><b>Postconditions:</b> {@code errors} is defensively copied into an unmodifiable list
 * via {@link List#copyOf(java.util.Collection)}, preventing representation exposure.
 *
 * @param success         {@code true} if the new ruleset compiled and replaced the active AST;
 *                        {@code false} if validation failed and the previous valid AST was retained
 * @param loadedRuleCount number of rules currently active in the engine after the reload attempt
 * @param errors          structured diagnostics collected during failed parsing or validation (empty on success)
 */
public record ReloadResult(
        boolean success,
        int loadedRuleCount,
        List<SyntaxDiagnostic> errors
) {
    /**
     * Compact constructor enforcing non-negative rule count and defensive copying of {@code errors}.
     *
     * <p><b>Preconditions:</b> {@code loadedRuleCount >= 0} and {@code errors} contains no null elements.
     * <p><b>Postconditions:</b> {@code errors} is an unmodifiable defensive copy.
     *
     * @throws IllegalArgumentException if {@code loadedRuleCount < 0}
     * @throws NullPointerException     if {@code errors} or any element inside {@code errors} is null
     */
    public ReloadResult {
        if (loadedRuleCount < 0) {
            throw new IllegalArgumentException("loadedRuleCount must be >= 0, got: " + loadedRuleCount);
        }
        errors = List.copyOf(Objects.requireNonNull(errors, "errors must not be null"));
    }
}
