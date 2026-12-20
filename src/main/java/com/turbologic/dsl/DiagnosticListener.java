package com.turbologic.dsl;

import com.turbologic.shared.SyntaxDiagnostic;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.util.List;

/** Collects ANTLR lexer and parser errors as diagnostics instead of printing them to stderr. */
final class DiagnosticListener extends BaseErrorListener {

    private final List<SyntaxDiagnostic> diagnostics;

    /** Creates a listener that appends every reported error to {@code diagnostics}. */
    DiagnosticListener(List<SyntaxDiagnostic> diagnostics) {
        this.diagnostics = diagnostics;
    }

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                            int column, String message, RecognitionException cause) {
        diagnostics.add(new SyntaxDiagnostic(line, column, message));
    }
}
