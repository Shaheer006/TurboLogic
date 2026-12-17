package com.turbologic.shared;

import java.util.List;
import java.util.Objects;

/**
 * Immutable evaluation summary returned by {@link RuleEngine#evaluate(java.util.Map)} for one car lap.
 *
 * <p>Captures all triggered {@code SAFETY} and {@code STRATEGY} rules, active safety vetoes,
 * approved actions, vetoed strategy actions, and unsilenced engineer radio calls.
 *
 * <p><b>Preconditions:</b> Every list parameter and every element contained within each list must be non-null.
 * <p><b>Postconditions:</b> Every component list is defensively copied via
 * {@link List#copyOf(java.util.Collection)}, guaranteeing complete immutability and zero representation exposure.
 *
 * @param triggeredSafetyRules   names of matched {@code SAFETY} rules in descending priority order
 * @param triggeredStrategyRules names of matched {@code STRATEGY} rules in descending priority order
 * @param activeVetoes           active safety veto tokens registered during safety evaluation
 * @param executedActions        ordered list of actions approved and executed
 * @param vetoedActions          ordered list of strategy actions blocked by active safety vetoes
 * @param radioMessages          ordered list of approved engineer radio messages (conflicting strategy radio excluded)
 */
public record EvaluationReport(
        List<String> triggeredSafetyRules,
        List<String> triggeredStrategyRules,
        List<String> activeVetoes,
        List<ActionRecord> executedActions,
        List<VetoedActionRecord> vetoedActions,
        List<RadioMessageRecord> radioMessages
) {
    /**
     * Compact constructor enforcing non-null parameters and defensive copying of all six lists.
     *
     * <p><b>Preconditions:</b> All six list parameters and their elements are non-null.
     * <p><b>Postconditions:</b> All six list components are unmodifiable defensive copies.
     *
     * @throws NullPointerException if any list parameter or any element within a list is null
     */
    public EvaluationReport {
        triggeredSafetyRules = List.copyOf(
                Objects.requireNonNull(triggeredSafetyRules, "triggeredSafetyRules must not be null"));
        triggeredStrategyRules = List.copyOf(
                Objects.requireNonNull(triggeredStrategyRules, "triggeredStrategyRules must not be null"));
        activeVetoes = List.copyOf(
                Objects.requireNonNull(activeVetoes, "activeVetoes must not be null"));
        executedActions = List.copyOf(
                Objects.requireNonNull(executedActions, "executedActions must not be null"));
        vetoedActions = List.copyOf(
                Objects.requireNonNull(vetoedActions, "vetoedActions must not be null"));
        radioMessages = List.copyOf(
                Objects.requireNonNull(radioMessages, "radioMessages must not be null"));
    }

    /**
     * Returns an empty {@code EvaluationReport} representing a neutral baseline cycle
     * where no rules triggered.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> All six lists in the returned report are empty and unmodifiable.
     *
     * @return an empty immutable {@code EvaluationReport}
     */
    public static EvaluationReport empty() {
        return new EvaluationReport(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
    }
}
