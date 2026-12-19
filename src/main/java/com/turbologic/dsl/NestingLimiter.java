package com.turbologic.dsl;

import com.turbologic.shared.SyntaxDiagnostic;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.util.List;

/**
 * Stops the parser before deeply nested source can overflow the call stack.
 *
 * <p>ANTLR parsers call themselves once per grammar rule, so the number of rules currently open
 * is the depth of the recursion. Each bracket opens 9 rules, which allows 54 nested brackets.
 */
final class NestingLimiter extends TurboDSLBaseListener {

    private static final int MAX_OPEN_RULES = 500;

    private final List<SyntaxDiagnostic> diagnostics;
    private int openRules = 0;

    /** Creates a limiter that reports to {@code diagnostics} before it stops the parser. */
    NestingLimiter(List<SyntaxDiagnostic> diagnostics) {
        this.diagnostics = diagnostics;
    }

    /** Counts the rule; throws ParseCancellationException if the limit is passed. */
    @Override
    public void enterEveryRule(ParserRuleContext ctx) {
        openRules++;
        if (openRules > MAX_OPEN_RULES) {
            Token token = ctx.getStart();
            diagnostics.add(new SyntaxDiagnostic(token.getLine(), token.getCharPositionInLine(),
                    "Expression is nested too deeply"));
            throw new ParseCancellationException("nesting limit reached");
        }
    }

    @Override
    public void exitEveryRule(ParserRuleContext ctx) {
        openRules--;
    }
}
