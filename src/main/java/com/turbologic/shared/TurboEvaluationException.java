package com.turbologic.shared;

import java.util.Objects;

/**
 * Exception raised when evaluating a TurboDSL rule or expression fails at runtime,
 * such as referencing a missing telemetry sensor path, dividing by zero, or encountering
 * an incompatible operand type.
 */
public class TurboEvaluationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructs a new {@code TurboEvaluationException} with the given detail message.
     *
     * <p><b>Preconditions:</b> {@code message} is non-null.
     * <p><b>Postconditions:</b> {@link #getMessage()} equals {@code message} and {@link #getCause()} is {@code null}.
     *
     * @param message descriptive explanation of the evaluation failure
     * @throws NullPointerException if {@code message} is null
     */
    public TurboEvaluationException(String message) {
        super(Objects.requireNonNull(message, "message must not be null"));
    }

    /**
     * Constructs a new {@code TurboEvaluationException} with the given detail message and cause.
     *
     * <p><b>Preconditions:</b> {@code message} is non-null.
     * <p><b>Postconditions:</b> {@link #getMessage()} equals {@code message} and {@link #getCause()} equals {@code cause}.
     *
     * @param message descriptive explanation of the evaluation failure
     * @param cause   underlying exception that triggered the evaluation failure, or {@code null}
     * @throws NullPointerException if {@code message} is null
     */
    public TurboEvaluationException(String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message must not be null"), cause);
    }
}
