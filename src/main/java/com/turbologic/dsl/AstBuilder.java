package com.turbologic.dsl;

import com.turbologic.model.RaceStateContext;
import com.turbologic.shared.SyntaxDiagnostic;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Visitor that turns an error-free ANTLR parse tree into the immutable TurboDSL syntax tree.
 *
 * <p>Problems the grammar cannot express, such as duplicate rule names, unknown fields, or
 * wrong argument counts, are added to the diagnostics list. The built tree must be discarded
 * if any were added.
 */
final class AstBuilder extends TurboDSLBaseVisitor<Expr> {

    /**
     * A chain such as {@code a OR b OR c} becomes a tree as deep as the chain is long, and
     * evaluating it is recursive. This limit keeps that recursion well within the call stack.
     */
    private static final int MAX_OPERATORS_PER_RULE = 200;

    private final List<SyntaxDiagnostic> diagnostics;
    private int operatorsInRule;

    AstBuilder(List<SyntaxDiagnostic> diagnostics) {
        this.diagnostics = diagnostics;
    }

    /** Builds every rule in source order. */
    List<Rule> buildRules(TurboDSLParser.ProgramContext program) {
        List<Rule> rules = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (TurboDSLParser.RuleDeclContext declaration : program.ruleDecl()) {
            Rule rule = buildRule(declaration);
            if (!names.add(rule.name())) {
                report(declaration.STRING().getSymbol(), "Duplicate rule name: " + rule.name());
            }
            rules.add(rule);
        }
        return rules;
    }

    private Rule buildRule(TurboDSLParser.RuleDeclContext ctx) {
        operatorsInRule = 0;
        Rule.Type type = Rule.Type.valueOf(ctx.ruleKind().getText());
        List<Rule.Action> actions = new ArrayList<>();
        for (TurboDSLParser.ActionCallContext call : ctx.actionList().actionCall()) {
            buildAction(call, type, actions);
        }
        Rule rule = new Rule(unquote(ctx.STRING().getText()), type,
                parsePriority(ctx.NUMBER().getSymbol()), visit(ctx.expr()), actions);
        if (operatorsInRule > MAX_OPERATORS_PER_RULE) {
            report(ctx.getStart(), "Rule has too many operators: " + operatorsInRule
                    + " (at most " + MAX_OPERATORS_PER_RULE + ")");
        }
        return rule;
    }

    private void buildAction(TurboDSLParser.ActionCallContext call, Rule.Type ruleType,
                             List<Rule.Action> actions) {
        Token nameToken = call.IDENT().getSymbol();
        List<Expr> arguments = call.expr().stream().map(this::visit).toList();
        ActionType type;
        try {
            type = ActionType.valueOf(nameToken.getText());
        } catch (IllegalArgumentException e) {
            report(nameToken, "Unknown action: " + nameToken.getText());
            return;
        }
        if (arguments.size() != type.argumentCount()) {
            report(nameToken, type + " takes " + type.argumentCount()
                    + " argument(s), got " + arguments.size());
        }
        if (type == ActionType.VETO && ruleType != Rule.Type.SAFETY) {
            report(nameToken, "Only SAFETY rules may use VETO");
        }
        actions.add(new Rule.Action(type, arguments));
    }

    private int parsePriority(Token token) {
        try {
            return Integer.parseInt(token.getText());
        } catch (NumberFormatException e) {
            report(token, "PRIORITY must be a whole number, got: " + token.getText());
            return 0;
        }
    }

    @Override
    public Expr visitExpr(TurboDSLParser.ExprContext ctx) {
        return visit(ctx.orExpr());
    }

    @Override
    public Expr visitOrExpr(TurboDSLParser.OrExprContext ctx) {
        return foldLeft(ctx, ctx.andExpr());
    }

    @Override
    public Expr visitAndExpr(TurboDSLParser.AndExprContext ctx) {
        return foldLeft(ctx, ctx.notExpr());
    }

    @Override
    public Expr visitNotExpr(TurboDSLParser.NotExprContext ctx) {
        return ctx.NOT() != null ? new Expr.Not(visit(ctx.notExpr())) : visit(ctx.cmpExpr());
    }

    @Override
    public Expr visitCmpExpr(TurboDSLParser.CmpExprContext ctx) {
        return foldLeft(ctx, ctx.addExpr());
    }

    @Override
    public Expr visitAddExpr(TurboDSLParser.AddExprContext ctx) {
        return foldLeft(ctx, ctx.mulExpr());
    }

    @Override
    public Expr visitMulExpr(TurboDSLParser.MulExprContext ctx) {
        return foldLeft(ctx, ctx.unaryExpr());
    }

    @Override
    public Expr visitUnaryExpr(TurboDSLParser.UnaryExprContext ctx) {
        return ctx.MINUS() != null ? new Expr.Negate(visit(ctx.unaryExpr())) : visit(ctx.primary());
    }

    @Override
    public Expr visitPrimary(TurboDSLParser.PrimaryContext ctx) {
        if (ctx.NUMBER() != null) {
            return new Expr.Literal(Double.parseDouble(ctx.NUMBER().getText()));
        }
        if (ctx.STRING() != null) {
            return new Expr.Literal(unquote(ctx.STRING().getText()));
        }
        if (ctx.BOOL() != null) {
            return new Expr.Literal(Boolean.parseBoolean(ctx.BOOL().getText()));
        }
        if (ctx.listLiteral() != null) {
            return visit(ctx.listLiteral());
        }
        return ctx.fieldPath() != null ? visit(ctx.fieldPath()) : visit(ctx.expr());
    }

    @Override
    public Expr visitListLiteral(TurboDSLParser.ListLiteralContext ctx) {
        return new Expr.ListLiteral(ctx.expr().stream().map(this::visit).toList());
    }

    @Override
    public Expr visitFieldPath(TurboDSLParser.FieldPathContext ctx) {
        String path = ctx.getText();
        if (!RaceStateContext.isKnownField(path)) {
            report(ctx.getStart(), "Unknown telemetry field: " + path);
        }
        return new Expr.FieldRef(path);
    }

    /**
     * Builds a left-associative chain, so {@code a - b - c} becomes {@code (a - b) - c}.
     * The children of {@code ctx} alternate: operand, operator, operand, operator, and so on.
     */
    private Expr foldLeft(ParserRuleContext ctx, List<? extends ParserRuleContext> operands) {
        operatorsInRule += operands.size() - 1;
        Expr result = visit(operands.get(0));
        for (int i = 1; i < operands.size(); i++) {
            Operator operator = Operator.fromSymbol(ctx.getChild(2 * i - 1).getText());
            result = new Expr.Binary(operator, result, visit(operands.get(i)));
        }
        return result;
    }

    /** Removes the surrounding quotes and resolves the two legal escapes, \" and \\. */
    private static String unquote(String quoted) {
        return quoted.substring(1, quoted.length() - 1).replaceAll("\\\\(.)", "$1");
    }

    private void report(Token token, String message) {
        diagnostics.add(new SyntaxDiagnostic(token.getLine(), token.getCharPositionInLine(), message));
    }
}
