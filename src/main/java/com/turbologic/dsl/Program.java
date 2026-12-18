package com.turbologic.dsl;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Immutable compiled ruleset, kept together with the source text it came from so that the
 * two can never disagree.
 *
 * @param rules  the rules in source order, defensively copied
 * @param source the TurboDSL text that was compiled
 */
public record Program(List<Rule> rules, String source) {

    /**
     * Copies the rules.
     *
     * <p><b>Preconditions:</b> both arguments are non-null, and {@code rules} has no null elements.
     * <p><b>Postconditions:</b> later changes to the caller's list have no effect here.
     *
     * @throws NullPointerException if a precondition is violated
     */
    public Program {
        rules = List.copyOf(rules);
        Objects.requireNonNull(source, "source must not be null");
    }

    /**
     * Returns the rules of one type, highest priority first.
     *
     * <p><b>Preconditions:</b> {@code type} is non-null.
     * <p><b>Postconditions:</b> the list is unmodifiable; equal priorities keep source order.
     *
     * @param type the rule type to select
     * @return the matching rules in execution order
     */
    public List<Rule> rulesByPriority(Rule.Type type) {
        return rules.stream()
                .filter(rule -> rule.type() == type)
                .sorted(Comparator.comparingInt(Rule::priority).reversed())
                .toList();
    }
}
