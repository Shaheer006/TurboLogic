package com.turbologic.dsl;

/** The binary operators of TurboDSL, each with its source symbol. */
public enum Operator {
    OR("OR"),
    AND("AND"),
    EQ("=="),
    NEQ("!="),
    LT("<"),
    LTE("<="),
    GT(">"),
    GTE(">="),
    IN("IN"),
    ADD("+"),
    SUBTRACT("-"),
    MULTIPLY("*"),
    DIVIDE("/");

    private final String symbol;

    Operator(String symbol) {
        this.symbol = symbol;
    }

    /**
     * Returns the operator as written in TurboDSL source.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> {@code fromSymbol(op.symbol()) == op}.
     *
     * @return the source symbol
     */
    public String symbol() {
        return symbol;
    }

    /**
     * Finds the operator with the given source symbol.
     *
     * <p><b>Preconditions:</b> {@code symbol} is a TurboDSL binary operator.
     * <p><b>Postconditions:</b> the result's {@link #symbol()} equals {@code symbol}.
     *
     * @param symbol source text, such as {@code "<="}
     * @return the matching operator
     * @throws IllegalArgumentException if no operator has that symbol
     */
    public static Operator fromSymbol(String symbol) {
        for (Operator operator : values()) {
            if (operator.symbol.equals(symbol)) {
                return operator;
            }
        }
        throw new IllegalArgumentException("Unknown operator: " + symbol);
    }
}
