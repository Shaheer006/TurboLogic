package com.turbologic.dsl;

import com.turbologic.shared.SyntaxDiagnostic;

import java.util.List;
import java.util.Optional;

/**
 * Immutable outcome of compiling TurboDSL source: either a program or the errors that prevented it.
 *
 * @param program the compiled program, or empty if there were errors
 * @param errors  every problem found, empty on success; defensively copied
 */
public record CompilationResult(Optional<Program> program, List<SyntaxDiagnostic> errors) {

    /**
     * Copies the errors and checks that the result is either a success or a failure.
     *
     * <p><b>Preconditions:</b> {@code program} is present exactly when {@code errors} is empty.
     * <p><b>Postconditions:</b> later changes to the caller's list have no effect here.
     *
     * @throws IllegalArgumentException if the precondition is violated
     */
    public CompilationResult {
        errors = List.copyOf(errors);
        if (program.isPresent() != errors.isEmpty()) {
            throw new IllegalArgumentException("a result must hold either a program or errors");
        }
    }
}
