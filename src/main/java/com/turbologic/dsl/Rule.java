package com.turbologic.dsl;

import java.util.List;

/**
 * Immutable TurboDSL rule: when {@code condition} holds, perform {@code actions} in order.
 *
 * @param name      unique rule name
 * @param type      SAFETY or STRATEGY
 * @param priority  rules with a higher priority run first within their type
 * @param condition the WHEN expression
 * @param actions   the THEN actions, defensively copied
 */
public record Rule(String name, Type type, int priority, Expr condition, List<Action> actions) {

    /** SAFETY rules run first and may veto the actions of STRATEGY rules. */
    public enum Type { SAFETY, STRATEGY }

    /**
     * One action call in a THEN clause.
     *
     * @param type      the action to perform
     * @param arguments the argument expressions, defensively copied
     */
    public record Action(ActionType type, List<Expr> arguments) {
        /**
         * Copies the arguments.
         *
         * <p><b>Preconditions:</b> {@code arguments} is non-null and has no null elements.
         * <p><b>Postconditions:</b> later changes to the caller's list have no effect here.
         *
         * @throws NullPointerException if a precondition is violated
         */
        public Action {
            arguments = List.copyOf(arguments);
        }
    }

    /**
     * Copies the actions.
     *
     * <p><b>Preconditions:</b> {@code actions} is non-null and has no null elements.
     * <p><b>Postconditions:</b> later changes to the caller's list have no effect here.
     *
     * @throws NullPointerException if a precondition is violated
     */
    public Rule {
        actions = List.copyOf(actions);
    }
}
