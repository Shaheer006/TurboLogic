package com.turbologic.shared;

import java.util.Objects;

/**
 * Exception representing a TurboDSL lexical, syntax, or AST construction error
 * with structured line and column coordinates for ANTLR4 diagnostics.
 */
public class TurboSyntaxException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int line;
    private final int column;

    /**
     * Constructs a new {@code TurboSyntaxException} with line, column, and diagnostic message.
     *
     * <p><b>Preconditions:</b> {@code line >= 0}, {@code column >= 0}, and {@code message} is non-null.
     * <p><b>Postconditions:</b> {@link #getLine()} equals {@code line}, {@link #getColumn()} equals
     * {@code column}, and {@link #getMessage()} equals {@code message}.
     *
     * @param line    1-based source line number (or {@code 0} for synthetic/EOF diagnostics)
     * @param column  0-based character offset within the line
     * @param message human-readable syntax diagnostic message
     * @throws IllegalArgumentException if {@code line < 0} or {@code column < 0}
     * @throws NullPointerException     if {@code message} is null
     */
    public TurboSyntaxException(int line, int column, String message) {
        this(line, column, message, null);
    }

    /**
     * Constructs a new {@code TurboSyntaxException} with line, column, diagnostic message, and cause.
     *
     * <p><b>Preconditions:</b> {@code line >= 0}, {@code column >= 0}, and {@code message} is non-null.
     * <p><b>Postconditions:</b> {@link #getLine()} equals {@code line}, {@link #getColumn()} equals
     * {@code column}, {@link #getMessage()} equals {@code message}, and {@link #getCause()} equals {@code cause}.
     *
     * @param line    1-based source line number (or {@code 0} for synthetic/EOF diagnostics)
     * @param column  0-based character offset within the line
     * @param message human-readable syntax diagnostic message
     * @param cause   underlying parser exception, or {@code null}
     * @throws IllegalArgumentException if {@code line < 0} or {@code column < 0}
     * @throws NullPointerException     if {@code message} is null
     */
    public TurboSyntaxException(int line, int column, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message must not be null"), cause);
        if (line < 0) {
            throw new IllegalArgumentException("line must be >= 0, got: " + line);
        }
        if (column < 0) {
            throw new IllegalArgumentException("column must be >= 0, got: " + column);
        }
        this.line = line;
        this.column = column;
    }

    /**
     * Returns the source line number associated with this syntax error.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is greater than or equal to {@code 0}.
     *
     * @return source line number
     */
    public int getLine() {
        return line;
    }

    /**
     * Returns the column offset associated with this syntax error.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is greater than or equal to {@code 0}.
     *
     * @return 0-based column offset
     */
    public int getColumn() {
        return column;
    }

    /**
     * Converts this exception into an immutable {@link SyntaxDiagnostic} DTO.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null {@link SyntaxDiagnostic} with matching
     * {@code line}, {@code column}, and {@code message}.
     *
     * @return immutable syntax diagnostic representing this exception
     */
    public SyntaxDiagnostic toDiagnostic() {
        return new SyntaxDiagnostic(line, column, getMessage());
    }
}
