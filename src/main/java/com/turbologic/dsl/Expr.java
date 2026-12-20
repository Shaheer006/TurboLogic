package com.turbologic.dsl;

import java.util.List;

/**
 * Immutable expression node of the TurboDSL syntax tree.
 *
 * <p>The interface is sealed, so the compiler checks that a {@code switch} over expressions
 * handles every kind of node.
 */
public sealed interface Expr {

    /**
     * A constant.
     *
     * @param value a Double, String, or Boolean
     */
    record Literal(Object value) implements Expr {
    }

    /**
     * A list, such as {@code ["SOFT", "MEDIUM"]}.
     *
     * @param elements the element expressions, defensively copied
     */
    record ListLiteral(List<Expr> elements) implements Expr {
        /**
         * Copies the elements.
         *
         * <p><b>Preconditions:</b> {@code elements} is non-null and has no null elements.
         * <p><b>Postconditions:</b> later changes to the caller's list have no effect here.
         *
         * @throws NullPointerException if a precondition is violated
         */
        public ListLiteral {
            elements = List.copyOf(elements);
        }
    }

    /**
     * A telemetry lookup.
     *
     * @param path dotted field path, such as {@code "tire.wear"}
     */
    record FieldRef(String path) implements Expr {
    }

    /**
     * Logical {@code NOT}.
     *
     * @param operand the negated condition
     */
    record Not(Expr operand) implements Expr {
    }

    /**
     * Arithmetic unary minus.
     *
     * @param operand the negated number
     */
    record Negate(Expr operand) implements Expr {
    }

    /**
     * A binary operation.
     *
     * @param operator the operator
     * @param left     the left operand
     * @param right    the right operand
     */
    record Binary(Operator operator, Expr left, Expr right) implements Expr {
    }
}
