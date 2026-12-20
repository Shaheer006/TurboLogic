package com.turbologic.engine;

import com.turbologic.dsl.Expr;
import com.turbologic.dsl.Operator;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.TurboEvaluationException;

import java.util.List;

/**
 * Computes the value of a TurboDSL expression against one telemetry snapshot.
 *
 * <p>Values are Double, Integer, String, Boolean, or List. Mixing incompatible types is an
 * error, never silently false. {@code AND} and {@code OR} skip the right side when the left
 * side decides the result, so a rule can guard a division with a check for zero.
 */
final class ExpressionEvaluator {

    /** Far below any sensor's resolution, far above the rounding error of telemetry-sized doubles. */
    private static final double TOLERANCE = 1e-9;

    private final RaceStateContext context;

    ExpressionEvaluator(RaceStateContext context) {
        this.context = context;
    }

    /** Evaluates a condition, requiring a boolean result. */
    boolean isTrue(Expr condition) {
        return asBoolean(evaluate(condition));
    }

    /** Evaluates any expression; throws TurboEvaluationException if it has no value. */
    Object evaluate(Expr expr) {
        return switch (expr) {
            case Expr.Literal literal -> literal.value();
            case Expr.ListLiteral list -> list.elements().stream().map(this::evaluate).toList();
            case Expr.FieldRef field -> context.get(field.path());
            case Expr.Not not -> !isTrue(not.operand());
            case Expr.Negate negate -> -asNumber(evaluate(negate.operand()));
            case Expr.Binary binary -> evaluateBinary(binary);
        };
    }

    private Object evaluateBinary(Expr.Binary binary) {
        if (binary.operator() == Operator.AND) {
            return isTrue(binary.left()) && isTrue(binary.right());
        }
        if (binary.operator() == Operator.OR) {
            return isTrue(binary.left()) || isTrue(binary.right());
        }
        Object left = evaluate(binary.left());
        Object right = evaluate(binary.right());
        return switch (binary.operator()) {
            case EQ -> areEqual(left, right);
            case NEQ -> !areEqual(left, right);
            case IN -> contains(right, left);
            case LT -> compare(asNumber(left), asNumber(right)) < 0;
            case LTE -> compare(asNumber(left), asNumber(right)) <= 0;
            case GT -> compare(asNumber(left), asNumber(right)) > 0;
            case GTE -> compare(asNumber(left), asNumber(right)) >= 0;
            case ADD -> asNumber(left) + asNumber(right);
            case SUBTRACT -> asNumber(left) - asNumber(right);
            case MULTIPLY -> asNumber(left) * asNumber(right);
            case DIVIDE -> divide(asNumber(left), asNumber(right));
            case AND, OR -> throw new AssertionError("handled above");
        };
    }

    private static double divide(double dividend, double divisor) {
        if (divisor == 0.0) {
            throw new TurboEvaluationException("Division by zero");
        }
        return dividend / divisor;
    }

    /**
     * Compares two numbers, returning a negative, zero, or positive result.
     *
     * <p>Numbers closer than {@link #TOLERANCE} count as equal. Without this, 2.2 + 1.2 would
     * be greater than 3.4, because doubles cannot store most decimal fractions exactly.
     */
    private static int compare(double left, double right) {
        int result = Math.abs(left - right) < TOLERANCE ? 0 : Double.compare(left, right);
        assert result == 0 || Math.abs(left - right) >= TOLERANCE
                : left + " and " + right + " differ only by rounding error";
        return result;
    }

    private static boolean contains(Object list, Object wanted) {
        if (!(list instanceof List<?> elements)) {
            throw new TurboEvaluationException("IN needs a list on its right side, got: " + list);
        }
        return elements.stream().anyMatch(element -> areEqual(wanted, element));
    }

    private static boolean areEqual(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b) {
            return compare(a.doubleValue(), b.doubleValue()) == 0; // so Integer 20 equals Double 20.0
        }
        if ((left instanceof String && right instanceof String)
                || (left instanceof Boolean && right instanceof Boolean)) {
            return left.equals(right);
        }
        throw new TurboEvaluationException("Cannot compare " + left + " with " + right);
    }

    private static boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new TurboEvaluationException("Expected a boolean, got: " + value);
    }

    private static double asNumber(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new TurboEvaluationException("Expected a number, got: " + value);
    }
}
