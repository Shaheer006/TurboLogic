package com.turbologic.shared;

import java.util.Objects;

/**
 * Immutable DTO representing a single TurboDSL lexical, syntax, or semantic validation diagnostic.
 *
 * <p><b>Preconditions:</b> {@code line >= 0}, {@code column >= 0}, and {@code message} is non-null.
 * <p><b>Postconditions:</b> All fields are immutable and satisfy their coordinate bounds.
 *
 * @param line    1-based source line number (or {@code 0} for synthetic/EOF diagnostics)
 * @param column  0-based character offset on the line
 * @param message human-readable diagnostic message
 */
public record SyntaxDiagnostic(
        int line,
        int column,
        String message
) {
    /**
     * Compact constructor enforcing non-negative line/column bounds and a non-null message.
     *
     * <p><b>Preconditions:</b> {@code line >= 0}, {@code column >= 0}, and {@code message != null}.
     * <p><b>Postconditions:</b> Constructs a valid immutable {@code SyntaxDiagnostic}.
     *
     * @throws IllegalArgumentException if {@code line < 0} or {@code column < 0}
     * @throws NullPointerException     if {@code message} is null
     */
    public SyntaxDiagnostic {
        if (line < 0) {
            throw new IllegalArgumentException("line must be >= 0, got: " + line);
        }
        if (column < 0) {
            throw new IllegalArgumentException("column must be >= 0, got: " + column);
        }
        Objects.requireNonNull(message, "message must not be null");
    }
}
