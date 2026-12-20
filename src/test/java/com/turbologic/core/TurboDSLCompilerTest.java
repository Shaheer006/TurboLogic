package com.turbologic.core;

import com.turbologic.dsl.CompilationResult;
import com.turbologic.dsl.Expr;
import com.turbologic.dsl.Operator;
import com.turbologic.dsl.Program;
import com.turbologic.dsl.Rule;
import com.turbologic.dsl.TurboDSLCompiler;
import com.turbologic.shared.SyntaxDiagnostic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - source: the canonical ruleset, lexer error, parser error, semantic error, several errors
 *   - semantic errors: duplicate name, unknown field, unknown action, argument count,
 *     VETO in a STRATEGY rule, fractional priority
 * Boundary Values:
 *   - empty source and comment-only source (the grammar needs at least one rule)
 *   - equal priorities (source order must be kept)
 * Rep-Exposure Attacks:
 *   - mutate the rule, action, and argument lists of a compiled program
 */
class TurboDSLCompilerTest {

    private static String rule(String name, String condition, String actions) {
        return "RULE \"" + name + "\" TYPE STRATEGY PRIORITY 10:\nWHEN " + condition + "\nTHEN " + actions + "\n";
    }

    private static Program compileValid(String source) {
        CompilationResult result = TurboDSLCompiler.compile(source);
        assertEquals(List.of(), result.errors());
        return result.program().orElseThrow();
    }

    private static Expr condition(String text) {
        return compileValid(rule("R", text, "RADIO(\"x\")")).rules().get(0).condition();
    }

    @Test
    void canonicalRulesetHasSixSafetyAndNineStrategyRules() throws IOException {
        Program program = compileValid(Files.readString(Path.of("rules", "f1_strategy.turbo")));

        assertEquals(15, program.rules().size());
        assertEquals(List.of(100, 98, 97, 96, 95, 94),
                program.rulesByPriority(Rule.Type.SAFETY).stream().map(Rule::priority).toList());
        assertEquals(List.of(92, 89, 88, 85, 82, 80, 78, 76, 74),
                program.rulesByPriority(Rule.Type.STRATEGY).stream().map(Rule::priority).toList());
    }

    // Each row gives the same expression without and with explicit grouping.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "true OR false AND false      | true OR (false AND false)",
            "NOT true AND false           | (NOT true) AND false",
            "NOT fuel.kg == 1             | NOT (fuel.kg == 1)",
            "fuel.kg < 1 + 2              | fuel.kg < (1 + 2)",
            "fuel.kg < 1 + 2 * 3          | fuel.kg < (1 + (2 * 3))",
            "fuel.kg < 9 - 3 - 2          | fuel.kg < ((9 - 3) - 2)",
            "fuel.kg < 8 / 4 / 2          | fuel.kg < ((8 / 4) / 2)",
            "fuel.kg < -1 * 2             | fuel.kg < ((-1) * 2)"
    })
    void precedenceAndAssociativityFollowTheGrammar(String implicit, String explicit) {
        assertEquals(condition(explicit), condition(implicit));
    }

    @Test
    void inBuildsAListComparison() {
        assertEquals(
                new Expr.Binary(Operator.IN, new Expr.FieldRef("tire.compound"), new Expr.ListLiteral(
                        List.of(new Expr.Literal("SOFT"), new Expr.Literal("HARD")))),
                condition("tire.compound IN [\"SOFT\", \"HARD\"]"));
    }

    @Test
    void stringEscapesAreResolved() {
        assertEquals(new Expr.Binary(Operator.EQ, new Expr.FieldRef("radio.tag"), new Expr.Literal("a\"b\\c")),
                condition("radio.tag == \"a\\\"b\\\\c\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "# only a comment", "RULE", "RULE \"A\" TYPE OTHER PRIORITY 1:"})
    void incompleteSourceGivesDiagnostics(String source) {
        CompilationResult result = TurboDSLCompiler.compile(source);

        assertTrue(result.program().isEmpty());
        assertTrue(result.errors().size() >= 1);
    }

    @Test
    void syntaxErrorsReportTheirPosition() {
        SyntaxDiagnostic lexerError =
                TurboDSLCompiler.compile(rule("R", "fuel.kg @ 1", "RADIO(\"x\")")).errors().get(0);
        SyntaxDiagnostic parserError =
                TurboDSLCompiler.compile(rule("R", "fuel.kg < ", "RADIO(\"x\")")).errors().get(0);

        assertEquals(2, lexerError.line());
        assertEquals(13, lexerError.column());
        assertEquals(3, parserError.line()); // THEN appears where an operand was expected
        assertEquals(0, parserError.column());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "tyre.wear > 1 | RADIO(\"x\")           | Unknown telemetry field: tyre.wear",
            "true          | LAUNCH(\"x\")          | Unknown action: LAUNCH",
            "true          | PROPOSE_PIT(\"x\")     | PROPOSE_PIT takes 2 argument(s), got 1",
            "true          | RADIO()                | RADIO takes 1 argument(s), got 0",
            "true          | VETO(\"PIT_CALL\")     | Only SAFETY rules may use VETO"
    })
    void semanticErrorsAreReported(String condition, String actions, String message) {
        List<SyntaxDiagnostic> errors = TurboDSLCompiler.compile(rule("R", condition, actions)).errors();

        assertEquals(List.of(message), errors.stream().map(SyntaxDiagnostic::message).toList());
    }

    @Test
    void duplicateNamesAndFractionalPrioritiesAreReportedTogether() {
        String source = rule("Same", "true", "RADIO(\"x\")")
                + rule("Same", "true", "RADIO(\"x\")").replace("10", "1.5");

        List<SyntaxDiagnostic> errors = TurboDSLCompiler.compile(source).errors();

        assertEquals(List.of("PRIORITY must be a whole number, got: 1.5", "Duplicate rule name: Same"),
                errors.stream().map(SyntaxDiagnostic::message).toList());
        assertEquals(List.of(4, 4), errors.stream().map(SyntaxDiagnostic::line).toList());
    }

    @Test
    void equalPrioritiesKeepSourceOrder() {
        Program program = compileValid(
                rule("B", "true", "RADIO(\"x\")") + rule("A", "true", "RADIO(\"x\")"));

        assertEquals(List.of("B", "A"),
                program.rulesByPriority(Rule.Type.STRATEGY).stream().map(Rule::name).toList());
    }

    @Test
    void compiledProgramCannotBeMutated() {
        Program program = compileValid(rule("R", "true", "RADIO(\"x\")"));
        Rule rule = program.rules().get(0);

        assertThrows(UnsupportedOperationException.class, () -> program.rules().clear());
        assertThrows(UnsupportedOperationException.class, () -> rule.actions().clear());
        assertThrows(UnsupportedOperationException.class, () -> rule.actions().get(0).arguments().clear());
    }

    @Test
    void rejectsNullSource() {
        assertThrows(IllegalArgumentException.class, () -> TurboDSLCompiler.compile(null));
    }
}
