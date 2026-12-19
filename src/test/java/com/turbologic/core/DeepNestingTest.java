package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.SyntaxDiagnostic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Regression tests for Bug #2 (see docs/BUG_LOG.md): oversized expressions crashed the engine
 * with a StackOverflowError instead of being rejected.
 *
 * Equivalence Partitions:
 *   - nesting by brackets, NOT, unary minus, or lists
 *   - long flat chains of one operator
 *   - size: ordinary, at the limit, far over the limit
 * Boundary Values:
 *   - 54 nested brackets (accepted) and 55 (rejected)
 *   - 200 operators in one rule (accepted) and 201 (rejected)
 *   - the largest accepted rules, run on half the default 1 MB stack
 * Rep-Exposure Attacks:
 *   - covered in RepExposureTest
 */
class DeepNestingTest {

    private static final RaceStateContext BASELINE =
            RaceStateContext.fromMap(TelemetryFixtures.baseline());

    private TurboDSLEngine engine;

    @BeforeEach
    void loadCanonicalRules() throws IOException {
        engine = TurboDSLEngine.fromFile(Path.of("rules", "f1_strategy.turbo"));
    }

    private static String rule(String condition) {
        return "RULE \"R\" TYPE STRATEGY PRIORITY 1:\nWHEN " + condition + "\nTHEN RADIO(\"x\")";
    }

    private static String brackets(int depth) {
        return "(".repeat(depth) + "true" + ")".repeat(depth);
    }

    private static String orChain(int operators) {
        return "false OR ".repeat(operators) + "true";
    }

    private void assertAcceptedAndFires(String condition) {
        assertEquals(new ReloadResult(true, 1, List.of()), engine.reloadRules(rule(condition)));
        assertEquals(List.of("R"), engine.evaluate(BASELINE.asMap()).triggeredStrategyRules());
    }

    private SyntaxDiagnostic assertRejected(String condition) {
        ReloadResult result = engine.reloadRules(rule(condition));

        assertFalse(result.success());
        assertEquals(15, result.loadedRuleCount());
        assertEquals(1, result.errors().size());
        assertEquals(15, engine.getLoadedRuleCount());
        return result.errors().get(0);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "(    | true    | )  | 1000",
            "(    | true    | )  | 100000",
            "NOT( | true    | )  | 100000",
            "-    | 1 == 1  | '' | 100000",
            "[    | 1       | ]  | 100000",
            "(    | true    | '' | 100000"
    })
    void deepNestingIsRejected(String open, String middle, String close, int depth) {
        SyntaxDiagnostic error = assertRejected(open.repeat(depth) + middle + close.repeat(depth));

        assertEquals("Expression is nested too deeply", error.message());
        assertEquals(2, error.line());
    }

    @Test
    void longNotChainIsRejected() {
        assertEquals("Expression is nested too deeply", assertRejected("NOT ".repeat(100_000) + "true").message());
    }

    @Test
    void longOperatorChainIsRejected() {
        assertTrue(assertRejected(orChain(100_000)).message().startsWith("Rule has too many operators"));
        assertTrue(assertRejected("0 < " + "1 + ".repeat(100_000) + "1").message()
                .startsWith("Rule has too many operators"));
    }

    @Test
    void ordinaryNestingIsAccepted() {
        assertAcceptedAndFires(brackets(50));
        assertAcceptedAndFires("NOT ".repeat(50) + "true");
        assertAcceptedAndFires("-".repeat(50) + "1 == 1");
    }

    @Test
    void bracketLimit() {
        assertAcceptedAndFires(brackets(54));
        engine = new TurboDSLEngine(engine.getCurrentRulesSource());
        assertFalse(engine.reloadRules(rule(brackets(55))).success());
    }

    @Test
    void operatorLimitAppliesToEachRule() {
        String atLimit = rule(orChain(200));

        assertAcceptedAndFires(orChain(200));
        assertTrue(engine.reloadRules(atLimit + "\n" + atLimit.replace("\"R\"", "\"S\"")).success());
        assertFalse(engine.reloadRules(rule(orChain(201))).success());
    }

    @Test
    void theLargestAcceptedRulesFitInHalfTheDefaultStack() throws InterruptedException {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread smallStack = new Thread(null, () -> {
            assertAcceptedAndFires("(".repeat(54) + orChain(200) + ")".repeat(54));
            assertAcceptedAndFires("NOT ".repeat(488) + "true");
        }, "small-stack", 512 * 1024);
        smallStack.setUncaughtExceptionHandler((thread, error) -> failure.set(error));

        smallStack.start();
        smallStack.join();

        assertNull(failure.get());
    }
}
