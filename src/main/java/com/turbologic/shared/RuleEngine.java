package com.turbologic.shared;

import java.util.Map;

/**
 * Deterministic rule evaluation contract shared between Track A (TurboDSL compiler/engine)
 * and Track B (live simulator, concurrency layer, and pit-wall API).
 *
 * <p>Implementations evaluate 2026 FIA Formula 1 {@code SAFETY} and {@code STRATEGY} rules
 * against an immutable single-lap telemetry snapshot using safety-first veto semantics.
 */
public interface RuleEngine {

    /**
     * Evaluates all currently loaded TurboDSL rules against a single-lap telemetry snapshot.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code telemetrySnapshot} is non-null and provides flat dotted telemetry keys
     *       (for example, {@code "tire.wear"}, {@code "track.pit_open"}) obeying the
     *       canonical 26-field schema and physical invariant bounds.</li>
     * </ul>
     *
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>Returns a non-null immutable {@link EvaluationReport} reflecting safety-first
     *       evaluation: matched {@code SAFETY} rules execute before {@code STRATEGY} rules
     *       (each ordered by descending priority), active safety vetoes block conflicting
     *       strategy actions, and conflicting strategy radio lines are silenced.</li>
     *   <li>Does not mutate {@code telemetrySnapshot}.</li>
     * </ul>
     *
     * @param telemetrySnapshot flat dotted key-value telemetry map for one car lap
     * @return an immutable evaluation report detailing triggered rules, vetoes, actions, and radio calls
     * @throws TurboEvaluationException if a required sensor path is missing, division by zero occurs,
     *                                  or runtime rule evaluation fails
     * @throws IllegalArgumentException if {@code telemetrySnapshot} is null or violates physical bounds
     */
    EvaluationReport evaluate(Map<String, Object> telemetrySnapshot) throws TurboEvaluationException;

    /**
     * Parses, validates, and atomically hot-reloads a TurboDSL ruleset from source text.
     *
     * <p><b>Preconditions:</b>
     * <ul>
     *   <li>{@code dslSourceText} is non-null.</li>
     * </ul>
     *
     * <p><b>Postconditions:</b>
     * <ul>
     *   <li>If {@code dslSourceText} is syntactically and semantically valid, replaces the active
     *       ruleset atomically and returns {@code ReloadResult(true, newCount, [])}.</li>
     *   <li>If parsing or validation fails, preserves the previously active valid ruleset without
     *       disruption and returns {@code ReloadResult(false, previousCount, diagnostics)} with
     *       one or more structured {@link SyntaxDiagnostic} entries.</li>
     * </ul>
     *
     * @param dslSourceText complete TurboDSL source program to compile and activate
     * @return an immutable {@link ReloadResult} indicating reload success, active rule count, and diagnostics
     */
    ReloadResult reloadRules(String dslSourceText);

    /**
     * Returns the TurboDSL source text corresponding to the currently active ruleset.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Returns a non-null string matching the last successfully loaded ruleset.
     *
     * @return the currently active TurboDSL source text
     */
    String getCurrentRulesSource();

    /**
     * Returns the number of rules currently loaded in the active ruleset.
     *
     * <p><b>Preconditions:</b> None.
     * <p><b>Postconditions:</b> Return value is greater than or equal to {@code 0}.
     *
     * @return count of active loaded rules
     */
    int getLoadedRuleCount();
}
