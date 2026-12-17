package com.turbologic.system;

import com.turbologic.shared.ActionRecord;
import com.turbologic.shared.AdvisorProposal;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.RadioInterpretation;
import com.turbologic.shared.RadioMessageRecord;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.SyntaxDiagnostic;
import com.turbologic.shared.TurboEvaluationException;
import com.turbologic.shared.TurboSyntaxException;
import com.turbologic.shared.VetoedActionRecord;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verification tests for the locked {@code com.turbologic.shared} contract package
 * and Maven starter scaffold configuration.
 *
 * <p><b>Testing Strategy:</b>
 * <ul>
 *   <li><b>Equivalence Partitions:</b> valid non-empty DTOs, empty-collection DTOs,
 *       exception constructors with/without cause, ANTLR4 generated visitor/listener presence.</li>
 *   <li><b>Boundary Values:</b> {@code line == 0}, {@code column == 0}, {@code loadedRuleCount == 0},
 *       {@code latencyMs == 0}, and invalid negative boundaries ({@code -1}) plus {@code null} arguments.</li>
 *   <li><b>Rep-Exposure Mutation Attempts:</b> mutating caller-owned {@link ArrayList} inputs after
 *       construction and attempting {@code add(...)} on lists returned by record accessors.</li>
 * </ul>
 */
class SharedContractTest {

    /**
     * Verifies that {@code maven-surefire-plugin} runs with {@code -ea} enabled so
     * {@code assert checkRep();} statements are always active during {@code mvn test}.
     */
    @Test
    void jvmAssertionsAreEnabledDuringSurefireRun() {
        boolean assertionsEnabled = false;
        assert (assertionsEnabled = true);
        assertTrue(assertionsEnabled, "Expected JVM assertions (-ea) to be enabled by maven-surefire-plugin");
    }

    /**
     * Equivalence Partition: valid DTO construction with mutable caller lists.
     * Rep-Exposure Mutation Attempt: mutating caller lists after construction and mutating
     * lists returned from {@link EvaluationReport}, {@link ActionRecord}, {@link VetoedActionRecord},
     * and {@link ReloadResult}.
     */
    @Test
    void recordDtosDefensivelyCopyAllListsAgainstRepExposure() {
        List<String> args = new ArrayList<>(List.of("PIT_CALL"));
        ActionRecord action = new ActionRecord("PitLaneClosedVeto", "SAFETY", 100, "VETO", args);
        args.add("MUTATED");
        assertEquals(List.of("PIT_CALL"), action.arguments());
        assertThrows(UnsupportedOperationException.class, () -> action.arguments().add("HACK"));

        List<String> vetoArgs = new ArrayList<>(List.of("MEDIUM"));
        VetoedActionRecord vetoed = new VetoedActionRecord(
                "SafetyCarCheapStopWindow", "PROPOSE_PIT", vetoArgs, "PIT_CALL");
        vetoArgs.clear();
        assertEquals(List.of("MEDIUM"), vetoed.arguments());
        assertThrows(UnsupportedOperationException.class, () -> vetoed.arguments().add("HACK"));

        List<String> safetyRules = new ArrayList<>(List.of("PitLaneClosedVeto"));
        List<String> strategyRules = new ArrayList<>(List.of("SafetyCarCheapStopWindow"));
        List<String> activeVetoes = new ArrayList<>(List.of("PIT_CALL"));
        List<ActionRecord> executed = new ArrayList<>(List.of(action));
        List<VetoedActionRecord> vetoedList = new ArrayList<>(List.of(vetoed));
        List<RadioMessageRecord> radioList = new ArrayList<>(
                List.of(new RadioMessageRecord("SAFETY", 100, "PitLaneClosedVeto", "Pit lane closed.")));

        EvaluationReport report = new EvaluationReport(
                safetyRules, strategyRules, activeVetoes, executed, vetoedList, radioList);

        // Mutate every input list after construction
        safetyRules.clear();
        strategyRules.clear();
        activeVetoes.clear();
        executed.clear();
        vetoedList.clear();
        radioList.clear();

        assertEquals(1, report.triggeredSafetyRules().size());
        assertEquals(1, report.triggeredStrategyRules().size());
        assertEquals(1, report.activeVetoes().size());
        assertEquals(1, report.executedActions().size());
        assertEquals(1, report.vetoedActions().size());
        assertEquals(1, report.radioMessages().size());

        // Returned lists must reject direct mutation
        assertThrows(UnsupportedOperationException.class, () -> report.triggeredSafetyRules().add("X"));
        assertThrows(UnsupportedOperationException.class, () -> report.triggeredStrategyRules().add("X"));
        assertThrows(UnsupportedOperationException.class, () -> report.activeVetoes().add("X"));
        assertThrows(UnsupportedOperationException.class, () -> report.executedActions().add(action));
        assertThrows(UnsupportedOperationException.class, () -> report.vetoedActions().add(vetoed));
        assertThrows(UnsupportedOperationException.class,
                () -> report.radioMessages().add(new RadioMessageRecord("STRATEGY", 50, "R", "M")));

        List<SyntaxDiagnostic> diagnostics = new ArrayList<>(List.of(new SyntaxDiagnostic(1, 0, "Unexpected token")));
        ReloadResult reloadResult = new ReloadResult(false, 15, diagnostics);
        diagnostics.clear();
        assertEquals(1, reloadResult.errors().size());
        assertThrows(UnsupportedOperationException.class,
                () -> reloadResult.errors().add(new SyntaxDiagnostic(2, 0, "Extra")));
    }

    /**
     * Boundary Values: zero boundaries (0 line/column/count/latency) succeed,
     * while negative boundaries (-1) and null fields fail fast.
     */
    @Test
    void boundaryValuesAndNullGuardsAreEnforced() {
        // Valid zero boundaries
        SyntaxDiagnostic zeroDiag = new SyntaxDiagnostic(0, 0, "EOF error");
        assertEquals(0, zeroDiag.line());
        assertEquals(0, zeroDiag.column());

        ReloadResult emptyReload = new ReloadResult(true, 0, List.of());
        assertTrue(emptyReload.success());
        assertEquals(0, emptyReload.loadedRuleCount());

        RadioInterpretation radio = new RadioInterpretation("All good", "NONE", "FALLBACK", 0L);
        assertEquals(0L, radio.latencyMs());

        AdvisorProposal proposal = new AdvisorProposal(false, "", "", "FALLBACK", 0L);
        assertFalse(proposal.enabled());
        assertEquals(0L, proposal.latencyMs());

        EvaluationReport empty = EvaluationReport.empty();
        assertTrue(empty.triggeredSafetyRules().isEmpty());
        assertTrue(empty.radioMessages().isEmpty());

        // Invalid negative boundaries
        assertThrows(IllegalArgumentException.class, () -> new SyntaxDiagnostic(-1, 0, "bad"));
        assertThrows(IllegalArgumentException.class, () -> new SyntaxDiagnostic(0, -1, "bad"));
        assertThrows(IllegalArgumentException.class, () -> new ReloadResult(false, -1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RadioInterpretation("x", "NONE", "FALLBACK", -1L));
        assertThrows(IllegalArgumentException.class, () -> new AdvisorProposal(true, "HOLD", "ok", "FALLBACK", -1L));

        // Null guards
        assertThrows(NullPointerException.class, () -> new ActionRecord("R", "SAFETY", 1, "VETO", null));
        assertThrows(NullPointerException.class,
                () -> new EvaluationReport(null, List.of(), List.of(), List.of(), List.of(), List.of()));
    }

    /**
     * Equivalence Partitions: custom shared exceptions carry expected messages, causes,
     * and line/column coordinates.
     */
    @Test
    void sharedExceptionsPreserveDiagnosticMetadata() {
        IllegalStateException cause = new IllegalStateException("root");
        TurboEvaluationException evalEx = new TurboEvaluationException("Missing path: tire.wear", cause);
        assertEquals("Missing path: tire.wear", evalEx.getMessage());
        assertEquals(cause, evalEx.getCause());

        TurboSyntaxException syntaxEx = new TurboSyntaxException(12, 4, "mismatched input");
        assertEquals(12, syntaxEx.getLine());
        assertEquals(4, syntaxEx.getColumn());
        assertEquals("mismatched input", syntaxEx.getMessage());
        assertEquals(new SyntaxDiagnostic(12, 4, "mismatched input"), syntaxEx.toDiagnostic());

        assertThrows(IllegalArgumentException.class, () -> new TurboSyntaxException(-1, 0, "bad"));
        assertThrows(IllegalArgumentException.class, () -> new TurboSyntaxException(1, -1, "bad"));
    }

    /**
     * Verifies that {@code antlr4-maven-plugin} generated the {@code TurboDSL} lexer, parser,
     * visitor, and listener classes into {@code com.turbologic.dsl}.
     */
    @Test
    void antlr4GeneratedVisitorAndListenerAreOnClasspath() throws ClassNotFoundException {
        Class.forName("com.turbologic.dsl.TurboDSLLexer");
        Class.forName("com.turbologic.dsl.TurboDSLParser");
        Class.forName("com.turbologic.dsl.TurboDSLVisitor");
        Class.forName("com.turbologic.dsl.TurboDSLBaseVisitor");
        Class.forName("com.turbologic.dsl.TurboDSLListener");
        Class.forName("com.turbologic.dsl.TurboDSLBaseListener");
    }
}
