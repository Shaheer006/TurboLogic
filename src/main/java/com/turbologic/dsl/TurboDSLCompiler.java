package com.turbologic.dsl;

import com.turbologic.shared.SyntaxDiagnostic;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Compiles TurboDSL source text: lexer, then parser, then {@link AstBuilder}. */
public final class TurboDSLCompiler {

    private TurboDSLCompiler() {
    }

    /**
     * Compiles a complete ruleset.
     *
     * <p><b>Preconditions:</b> {@code source} is non-null.
     * <p><b>Postconditions:</b> the result holds a program if {@code source} is valid, and
     * otherwise at least one diagnostic. Invalid source never causes an exception or any output
     * to stderr.
     *
     * @param source complete TurboDSL text
     * @return the compiled program or the errors found
     * @throws IllegalArgumentException if {@code source} is null
     */
    public static CompilationResult compile(String source) {
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        List<SyntaxDiagnostic> diagnostics = new ArrayList<>();
        DiagnosticListener listener = new DiagnosticListener(diagnostics);

        TurboDSLLexer lexer = new TurboDSLLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        lexer.addErrorListener(listener);

        TurboDSLParser parser = new TurboDSLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(listener);
        parser.addParseListener(new NestingLimiter(diagnostics));

        TurboDSLParser.ProgramContext tree;
        try {
            tree = parser.program();
        } catch (ParseCancellationException e) {
            return new CompilationResult(Optional.empty(), diagnostics); // reported by NestingLimiter
        }
        if (!diagnostics.isEmpty()) {
            return new CompilationResult(Optional.empty(), diagnostics); // the tree may have gaps
        }
        List<Rule> rules = new AstBuilder(diagnostics).buildRules(tree);
        return diagnostics.isEmpty()
                ? new CompilationResult(Optional.of(new Program(rules, source)), List.of())
                : new CompilationResult(Optional.empty(), diagnostics);
    }
}
