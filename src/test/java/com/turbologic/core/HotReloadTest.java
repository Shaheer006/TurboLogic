package com.turbologic.core;

import com.turbologic.engine.TurboDSLEngine;
import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.EvaluationReport;
import com.turbologic.shared.ReloadResult;
import com.turbologic.shared.SyntaxDiagnostic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Equivalence Partitions:
 *   - damage to the canonical source: cut off, missing token, illegal character, unclosed string,
 *     misspelled keyword, duplicate rule
 *   - reload sequence: valid, then invalid, then valid
 *   - threads: evaluations running during reloads
 * Boundary Values:
 *   - one error, and several independent errors in one source
 * Rep-Exposure Attacks:
 *   - covered in RepExposureTest
 */
class HotReloadTest {

    private static final Path RULES = Path.of("rules", "f1_strategy.turbo");

    private String canonical;
    private TurboDSLEngine engine;

    @BeforeEach
    void loadCanonicalRules() throws IOException {
        canonical = Files.readString(RULES);
        engine = new TurboDSLEngine(canonical);
    }

    private static String rule(String name, String mode) {
        return "RULE \"" + name + "\" TYPE STRATEGY PRIORITY 1: WHEN true THEN SET_MODE(\"" + mode + "\")\n";
    }

    private void assertRejectedWithoutDamage(String source) {
        ReloadResult result = engine.reloadRules(source);

        assertFalse(result.success());
        assertEquals(15, result.loadedRuleCount());
        assertFalse(result.errors().isEmpty());
        assertTrue(result.errors().stream().allMatch(error -> error.line() >= 1));
        assertEquals(canonical, engine.getCurrentRulesSource());
    }

    // Each row removes or replaces the first occurrence of some text in the canonical rules.
    @ParameterizedTest
    @ValueSource(strings = {"PRIORITY=>", "WHEN=>", "THEN=>", "SAFETY=>SAFTEY", "track.pit_open=>track..pit_open",
            "===>=", "VETO(=>VETO", "\"PIT_CALL\"=>\"PIT_CALL", "false=>false $", "AND=>AND AND"})
    void damagedSourceIsRejected(String edit) {
        int arrow = edit.lastIndexOf("=>");
        String target = edit.substring(0, arrow);
        // Skip the header comment, which mentions some of the same words.
        int start = canonical.indexOf(target, canonical.indexOf("\nRULE \""));

        assertRejectedWithoutDamage(canonical.substring(0, start) + edit.substring(arrow + 2)
                + canonical.substring(start + target.length()));
    }

    @Test
    void truncatedAndDuplicatedSourcesAreRejected() {
        assertRejectedWithoutDamage(canonical.substring(0, canonical.lastIndexOf("THEN")));
        assertRejectedWithoutDamage(canonical + "\n" + canonical);
    }

    @Test
    void theParserRecoversAndReportsErrorsInSeparateRules() {
        String source = rule("A", "X").replace("true", "") + rule("B", "X") + rule("C", "X").replace("true", "");

        List<SyntaxDiagnostic> errors = engine.reloadRules(source).errors();

        assertEquals(List.of(1, 3), errors.stream().map(SyntaxDiagnostic::line).distinct().toList());
    }

    @Test
    void syntaxErrorsAreNotPrinted() {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            engine.reloadRules("RULE @ broken");
        } finally {
            System.setErr(original);
        }
        assertEquals("", captured.toString());
    }

    @Test
    void engineRecoversAfterAFailedReload() {
        assertTrue(engine.reloadRules(rule("A", "ONE")).success());
        assertFalse(engine.reloadRules("RULE").success());
        assertEquals(1, engine.getLoadedRuleCount());
        assertTrue(engine.reloadRules(canonical).success());
        assertEquals(15, engine.getLoadedRuleCount());
    }

    /*
     * Both rulesets have two rules that always fire. An evaluation that saw a half-finished
     * reload would report a mix of names from the two.
     */
    @Test
    @Timeout(30)
    void concurrentEvaluationsNeverSeeAMixedRuleset() throws Exception {
        String first = rule("A1", "X") + rule("A2", "X");
        String second = rule("B1", "X") + rule("B2", "X");
        Map<String, Object> snapshot = RaceStateContext.fromMap(TelemetryFixtures.baseline()).asMap();
        engine.reloadRules(first);

        int readers = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(readers + 1);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            tasks.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < 300; i++) {
                    assertTrue(engine.reloadRules(i % 2 == 0 ? second : first).success());
                    assertFalse(engine.reloadRules("RULE").success());
                }
                return null;
            }));
            for (int reader = 0; reader < readers; reader++) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 1000; i++) {
                        EvaluationReport report = engine.evaluate(snapshot);
                        assertTrue(report.triggeredStrategyRules().equals(List.of("A1", "A2"))
                                || report.triggeredStrategyRules().equals(List.of("B1", "B2")));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> task : tasks) {
                task.get(); // rethrows any failure from the worker threads
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
