package ai.koryki.ossie.expression;

import ai.koryki.iql.functions.StandardFunctions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

/**
 * An Ossie expression ({@code OSSIE_SQL_2026}) written as KQL.
 *
 * <p>koryki-core has no aliases: a function that does the same under another name exists once,
 * under koryki's name. The names Ossie uses are translated here ({@code STDDEV} is {@code
 * stddev_samp}, {@code LENGTH} is {@code char_length}, {@code IFNULL} is {@code coalesce}), and so
 * are the forms KQL writes differently: {@code CASE WHEN} is {@code case(…)}, {@code a || b} is
 * {@code concat}, {@code COUNT(DISTINCT x)} is {@code count_distinct(x)}, {@code SUM(x) FILTER
 * (WHERE p)} is {@code sum(case(p, x))}, {@code CAST(x AS INT)} is {@code to_integer(x)}.
 *
 * <p>What KQL cannot say is reported in {@link Result#problems()} and never guessed: a function
 * koryki does not have, a date part it has no function for, {@code NULLS FIRST}, {@code RANGE}
 * frames, boolean literals, a {@code TRY_CAST} to a type without a {@code try_to_*}. The text of
 * such an expression is still produced, as far as it goes, so that a message can show it.
 */
public final class OssieToKql {

    /**
     * @param kql the expression as KQL
     * @param problems why it is not an expression KQL can take; empty if it is one
     */
    public record Result(String kql, List<String> problems) {
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    /** Functions that are the same function under another name, one to one. */
    static final Map<String, String> RENAMES =
            Map.ofEntries(
                    Map.entry("stddev", "stddev_samp"),
                    Map.entry("variance", "var_samp"),
                    Map.entry("length", "char_length"),
                    Map.entry("startswith", "starts_with"),
                    Map.entry("endswith", "ends_with"),
                    Map.entry("ceiling", "ceil"),
                    Map.entry("truncate", "trunc"),
                    Map.entry("regexp_extract", "regexp_substr"),
                    Map.entry("charindex", "position"),
                    Map.entry("ifnull", "coalesce"),
                    Map.entry("nvl", "coalesce"),
                    Map.entry("if", "case"),
                    Map.entry("iff", "case"),
                    Map.entry("dayofmonth", "day"),
                    Map.entry("substr", "substring"),
                    Map.entry("lcase", "lower"),
                    Map.entry("ucase", "upper"),
                    Map.entry("pow", "power"));

    /** The names of the calls that are not functions of the catalog but forms of KQL. */
    private static final Set<String> KQL_FORMS = Set.of("agg", "case");

    /**
     * What {@code CAST(x AS type)} is, by the name of the type; the types with a precision apart.
     */
    private static final Map<String, String> CASTS =
            Map.ofEntries(
                    Map.entry("int", "to_integer"),
                    Map.entry("integer", "to_integer"),
                    Map.entry("bigint", "to_bigint"),
                    Map.entry("long", "to_bigint"),
                    Map.entry("smallint", "to_smallint"),
                    Map.entry("tinyint", "to_smallint"),
                    Map.entry("float", "to_float"),
                    Map.entry("real", "to_float"),
                    Map.entry("double", "to_double"),
                    Map.entry("doubleprecision", "to_double"),
                    Map.entry("string", "to_text"),
                    Map.entry("text", "to_text"),
                    Map.entry("varchar", "to_text"),
                    Map.entry("char", "to_text"),
                    Map.entry("boolean", "to_boolean"),
                    Map.entry("bool", "to_boolean"),
                    Map.entry("date", "to_date"),
                    Map.entry("time", "to_time"),
                    Map.entry("timestamp", "to_timestamp"),
                    Map.entry("timestamp_ntz", "to_timestamp"),
                    Map.entry("datetime", "to_timestamp"));

    private static final Set<String> DECIMALS = Set.of("decimal", "numeric", "number", "dec");

    /** {@code EXTRACT} and {@code DATE_PART}: the parts KQL has a function for. */
    private static final Set<String> PARTS =
            Set.of(
                    "year",
                    "quarter",
                    "month",
                    "week",
                    "day",
                    "dayofweek",
                    "dayofyear",
                    "hour",
                    "minute",
                    "second");

    private static final Set<String> KNOWN =
            StandardFunctions.registry().names().stream()
                    .map(n -> n.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());

    private final int[] cps;
    private final List<String> problems = new ArrayList<>();

    private OssieToKql(String expression) {
        this.cps = expression.codePoints().toArray();
    }

    /**
     * @throws ExpressionSyntaxException if the grammar does not accept the expression
     */
    public static Result translate(String expression) {
        OssieToKql t = new OssieToKql(expression);
        String kql = t.t(OssieExpressions.parse(expression));
        return new Result(kql, List.copyOf(t.problems));
    }

    // ---------------------------------------------------------------------------------------------

    private String t(ParseTree node) {
        if (node instanceof TerminalNode terminal) {
            return terminal(terminal.getSymbol());
        }
        if (node instanceof OssieExpressionParser.LikeExprContext c) {
            return like(c);
        }
        if (node instanceof OssieExpressionParser.BetweenExprContext c && c.NOT() != null) {
            return "NOT "
                    + t(c.valueExpr(0))
                    + " BETWEEN "
                    + t(c.valueExpr(1))
                    + " AND "
                    + t(c.valueExpr(2));
        }
        if (node instanceof OssieExpressionParser.InListExprContext c && c.NOT() != null) {
            return "NOT "
                    + t(c.valueExpr(0))
                    + " IN ("
                    + c.valueExpr().stream().skip(1).map(this::t).collect(Collectors.joining(", "))
                    + ")";
        }
        if (node instanceof OssieExpressionParser.IsNullExprContext c) {
            // KQL tests for blank with ISNULL, and says "is not" with a NOT in front
            return (c.NOT() != null ? "NOT " : "") + t(c.valueExpr()) + " ISNULL";
        }
        if (node instanceof OssieExpressionParser.IsDistinctFromExprContext c) {
            // the null-safe comparison: IS DISTINCT FROM is DISTINCT, IS NOT DISTINCT FROM its NOT
            return (c.NOT() != null ? "NOT " : "")
                    + t(c.valueExpr(0))
                    + " DISTINCT "
                    + t(c.valueExpr(1));
        }
        if (node instanceof OssieExpressionParser.MultiplicativeValueContext c
                && c.op.getType() == OssieExpressionLexer.PERCENT) {
            return "mod(" + t(c.valueExpr(0)) + ", " + t(c.valueExpr(1)) + ")";
        }
        if (node instanceof OssieExpressionParser.AdditiveValueContext c
                && c.op.getType() == OssieExpressionLexer.CONCAT) {
            return concat(c);
        }
        if (node instanceof OssieExpressionParser.UnaryValueContext c
                && c.op.getType() == OssieExpressionLexer.PLUS) {
            return t(c.valueExpr());
        }
        if (node instanceof OssieExpressionParser.CaseExprContext c) {
            return caseOf(c);
        }
        if (node instanceof OssieExpressionParser.CastExprContext c) {
            return cast(c);
        }
        if (node instanceof OssieExpressionParser.ExtractExprContext c) {
            return part(unquote(c.field.getText()), t(c.expr()), "EXTRACT");
        }
        if (node instanceof OssieExpressionParser.PositionExprContext c) {
            return "position(" + t(c.expr(0)) + ", " + t(c.expr(1)) + ")";
        }
        if (node instanceof OssieExpressionParser.CurrentDatetimeContext c) {
            if (c.CURRENT_DATE() != null) {
                return "today()";
            }
            if (c.CURRENT_TIMESTAMP() != null) {
                return "now()";
            }
            return unsupported("CURRENT_TIME: KQL has no time of day without a date", c);
        }
        if (node instanceof OssieExpressionParser.BooleanLiteralContext c) {
            return unsupported(
                    "the literal " + c.getText().toUpperCase(Locale.ROOT) + ": KQL has none", c);
        }
        if (node instanceof OssieExpressionParser.StringLiteralContext c) {
            return string(c.STRING().getText(), c);
        }
        if (node instanceof OssieExpressionParser.TypedLiteralContext c) {
            String text = string(c.STRING().getText(), c);
            return (c.typeName.getType() == OssieExpressionLexer.DATE
                            ? "to_date("
                            : c.typeName.getType() == OssieExpressionLexer.TIME
                                    ? "to_time("
                                    : "to_timestamp(")
                    + text
                    + ")";
        }
        if (node instanceof OssieExpressionParser.FunctionCallContext c) {
            return call(c);
        }
        return children(node);
    }

    /**
     * A text literal. SQL writes a quote inside it as {@code ''}; KQL writes {@code \'}, and a
     * backslash is an ordinary character there, except that the lexer reads {@code \'} as the
     * escape. A backslash directly before a quote in the value has no KQL spelling.
     */
    private String string(String token, ParserRuleContext at) {
        String body = token.substring(1, token.length() - 1);
        if (!body.contains("''")) {
            return token;
        }
        if (body.contains("\\''")) {
            return unsupported(
                    "a text literal with a backslash before a quote: KQL cannot write it", at);
        }
        return "'" + body.replace("''", "\\'") + "'";
    }

    /** The children as written, with what lies between them (blanks, comments) kept. */
    private String children(ParseTree node) {
        StringBuilder out = new StringBuilder();
        int pos = -1;
        for (int i = 0; i < node.getChildCount(); i++) {
            ParseTree child = node.getChild(i);
            Token start;
            Token stop;
            if (child instanceof TerminalNode terminal) {
                start = terminal.getSymbol();
                stop = start;
            } else {
                start = ((ParserRuleContext) child).getStart();
                stop = ((ParserRuleContext) child).getStop();
            }
            if (start == null || stop == null || start.getType() == Token.EOF) {
                continue;
            }
            if (pos >= 0 && start.getStartIndex() > pos) {
                out.append(new String(cps, pos, start.getStartIndex() - pos));
            }
            out.append(t(child));
            pos = stop.getStopIndex() + 1;
        }
        return out.toString();
    }

    /** A word of the grammar as KQL has it: keywords in capitals, {@code !=} as {@code <>}. */
    private static String terminal(Token token) {
        if (token.getType() == Token.EOF) {
            return "";
        }
        if (token.getType() == OssieExpressionLexer.NEQ) {
            return "<>";
        }
        String text = token.getText();
        if (token.getType() != OssieExpressionLexer.IDENTIFIER && text.matches("[A-Za-z_]+")) {
            return text.toUpperCase(Locale.ROOT);
        }
        return text;
    }

    private String like(OssieExpressionParser.LikeExprContext c) {
        String left = t(c.valueExpr(0));
        String right = t(c.valueExpr(1));
        boolean insensitive = c.op.getType() == OssieExpressionLexer.ILIKE;
        if (insensitive) {
            // KQL's LIKE follows the collation of the column; the case is folded on both sides
            left = "lower(" + left + ")";
            right = "lower(" + right + ")";
        }
        return (c.NOT() != null ? "NOT " : "") + left + " LIKE " + right;
    }

    /**
     * {@code a || b || c}. SQL's operator is NULL when an operand is; KQL's {@code concat} leaves a
     * NULL operand out. So the join is {@code case(NOT (a ISNULL OR b ISNULL), concat(a, b, c))},
     * which is NULL when an operand is, for the operands that can be: a text literal cannot.
     */
    private String concat(OssieExpressionParser.AdditiveValueContext c) {
        List<String> operands = new ArrayList<>();
        operands(c, operands);
        List<String> blanks = new ArrayList<>();
        for (String operand : operands) {
            if (!operand.startsWith("'")) {
                blanks.add(
                        (operand.matches("[\\w.]+") ? operand : "(" + operand + ")") + " ISNULL");
            }
        }
        String joined = "concat(" + String.join(", ", operands) + ")";
        if (blanks.isEmpty()) {
            return joined;
        }
        String none =
                blanks.size() == 1
                        ? "NOT " + blanks.get(0)
                        : "NOT (" + String.join(" OR ", blanks) + ")";
        return "case(" + none + ", " + joined + ")";
    }

    /** The operands of a chain of {@code ||}, left to right, translated. */
    private void operands(OssieExpressionParser.ValueExprContext node, List<String> out) {
        if (node instanceof OssieExpressionParser.AdditiveValueContext c
                && c.op.getType() == OssieExpressionLexer.CONCAT) {
            operands(c.valueExpr(0), out);
            operands(c.valueExpr(1), out);
        } else {
            out.add(t(node));
        }
    }

    private String caseOf(OssieExpressionParser.CaseExprContext c) {
        List<String> args = new ArrayList<>();
        String operand = c.operand == null ? null : t(c.operand);
        for (var when : c.whenClause()) {
            String condition = t(when.condition);
            args.add(operand == null ? condition : operand + " = " + condition);
            args.add(t(when.result));
        }
        if (c.elseResult != null) {
            args.add(t(c.elseResult));
        }
        return "case(" + String.join(", ", args) + ")";
    }

    private String cast(OssieExpressionParser.CastExprContext c) {
        String value = t(c.expr());
        boolean attempt = c.TRY_CAST() != null;
        String type = unquote(c.dataType().identifier().getText()).toLowerCase(Locale.ROOT);
        var numbers = c.dataType().NUMBER();
        if (DECIMALS.contains(type)) {
            // a decimal of no stated precision is Ossie's engine's choice; KQL wants it written
            if (numbers.isEmpty()) {
                return unsupported(
                        (attempt ? "TRY_CAST" : "CAST")
                                + " to "
                                + type.toUpperCase(Locale.ROOT)
                                + " without a precision",
                        c);
            }
            String scale = numbers.size() > 1 ? numbers.get(1).getText() : "0";
            return (attempt ? "try_to_decimal(" : "to_decimal(")
                    + value
                    + ", "
                    + numbers.get(0).getText()
                    + ", "
                    + scale
                    + ")";
        }
        String function = CASTS.get(type);
        if (function == null) {
            return unsupported(
                    (attempt ? "TRY_CAST" : "CAST")
                            + " to "
                            + type.toUpperCase(Locale.ROOT)
                            + ": no such type",
                    c);
        }
        if (attempt) {
            // KQL's blank-on-failure conversions read text and exist for these types only
            String tried = "try_" + function;
            if (!KNOWN.contains(tried)) {
                return unsupported(
                        "TRY_CAST to " + type.toUpperCase(Locale.ROOT) + ": KQL has no " + tried,
                        c);
            }
            function = tried;
        }
        return function + "(" + value + ")";
    }

    /** One date part of a value, as the function KQL has for it. */
    private String part(String part, String value, String form) {
        String p = part.toLowerCase(Locale.ROOT);
        if (!PARTS.contains(p)) {
            return unsupported(
                    form + " of " + part.toUpperCase(Locale.ROOT) + ": no such part in KQL", null);
        }
        return p + "(" + value + ")";
    }

    // ---------------------------------------------------------------------------------------------

    private String call(OssieExpressionParser.FunctionCallContext c) {
        String name = unquote(c.name.getText()).toLowerCase(Locale.ROOT);
        List<OssieExpressionParser.ExprContext> exprs = c.expr();
        List<String> args =
                exprs.stream().map(this::t).collect(Collectors.toCollection(ArrayList::new));
        boolean star = c.STAR() != null;
        boolean distinct = c.DISTINCT() != null;
        String filter = c.filterClause() == null ? null : t(c.filterClause().expr());
        // the argument a FILTER restricts: the value that is aggregated
        int valueAt = 0;

        if (c.withinGroup() != null) {
            var within = c.withinGroup();
            String quantile =
                    switch (name) {
                        case "percentile_cont" -> "quantile_cont";
                        case "percentile_disc" -> "quantile_disc";
                        default -> null;
                    };
            if (quantile == null || within.sortItem().size() != 1 || args.size() != 1) {
                problems.add(name.toUpperCase(Locale.ROOT) + " … WITHIN GROUP: not a percentile");
            } else {
                var sort = within.sortItem(0);
                if (sort.direction != null
                        && sort.direction.getType() == OssieExpressionLexer.DESC) {
                    problems.add(
                            name.toUpperCase(Locale.ROOT)
                                    + ": a descending order; state the fraction from the top");
                }
                if (sort.NULLS() != null) {
                    problems.add(name.toUpperCase(Locale.ROOT) + ": NULLS FIRST/LAST");
                }
                name = quantile;
                args.add(t(sort.expr()));
                valueAt = 1;
            }
        } else if (star) {
            // COUNT(*) is count() in KQL; the rows of a FILTER are counted as ones
            name = name.equals("count") ? "count" : name;
            if (!name.equals("count")) {
                problems.add(name.toUpperCase(Locale.ROOT) + "(*): only COUNT takes a star");
            }
        }

        if (distinct) {
            if (name.equals("count")) {
                name = "count_distinct";
            } else {
                problems.add(
                        name.toUpperCase(Locale.ROOT)
                                + "(DISTINCT …): KQL has a distinct count, no other distinct aggregate");
            }
        }

        String rewritten = special(name, c, args);
        if (rewritten != null) {
            return window(rewritten, c);
        }
        name = RENAMES.getOrDefault(name, name);
        if (!KNOWN.contains(name) && !KQL_FORMS.contains(name)) {
            problems.add(
                    "the function "
                            + unquote(c.name.getText()).toUpperCase(Locale.ROOT)
                            + " is not a function of KQL");
        }
        if (filter != null) {
            if (star) {
                args.add("case(" + filter + ", 1)");
            } else if (args.size() > valueAt) {
                args.set(valueAt, "case(" + filter + ", " + args.get(valueAt) + ")");
            } else {
                problems.add(name + ": FILTER on a call without an argument");
            }
        }
        return window(name + "(" + String.join(", ", args) + ")", c);
    }

    /**
     * The functions that are not a rename: another shape of arguments. Null if {@code name} is not
     * one.
     */
    private String special(
            String name, OssieExpressionParser.FunctionCallContext c, List<String> args) {
        List<OssieExpressionParser.ExprContext> exprs = c.expr();
        switch (name) {
            case "nvl2":
                if (args.size() == 3) {
                    return "case(NOT "
                            + args.get(0)
                            + " ISNULL, "
                            + args.get(1)
                            + ", "
                            + args.get(2)
                            + ")";
                }
                return null;
            case "zeroifnull":
                if (args.size() == 1) {
                    return "coalesce(" + args.get(0) + ", 0)";
                }
                return null;
            case "nullifzero":
                if (args.size() == 1) {
                    return "nullif(" + args.get(0) + ", 0)";
                }
                return null;
            case "date_part":
                if (args.size() == 2) {
                    return part(
                            unquote(exprs.get(0).getText().replace("'", "")),
                            args.get(1),
                            "DATE_PART");
                }
                return null;
            case "dateadd":
                return args.size() == 3 ? dateAdd(exprs.get(0), args) : null;
            case "datediff":
                return args.size() == 3 ? dateDiff(exprs.get(0), args) : null;
            case "to_date", "to_timestamp":
                if (args.size() == 2) {
                    return unsupported(
                            name.toUpperCase(Locale.ROOT)
                                    + " with a format: the format tokens of KQL's parse functions are not Ossie's",
                            c);
                }
                return null;
            default:
                return null;
        }
    }

    private String dateAdd(OssieExpressionParser.ExprContext part, List<String> args) {
        String p = part.getText().replace("'", "").toLowerCase(Locale.ROOT);
        String n = args.get(1);
        String value = args.get(2);
        return switch (p) {
            case "year", "years", "yy", "yyyy" -> "year_add(" + value + ", " + n + ")";
            case "month", "months", "mm" -> "month_add(" + value + ", " + n + ")";
            case "quarter", "quarters" -> "month_add(" + value + ", (" + n + ") * 3)";
            case "week", "weeks" -> "day_add(" + value + ", (" + n + ") * 7)";
            case "day", "days", "dd" -> "day_add(" + value + ", " + n + ")";
            default ->
                    unsupported(
                            "DATEADD of "
                                    + p.toUpperCase(Locale.ROOT)
                                    + ": KQL adds years, months and days",
                            part);
        };
    }

    private String dateDiff(OssieExpressionParser.ExprContext part, List<String> args) {
        String p = part.getText().replace("'", "").toLowerCase(Locale.ROOT);
        String from = args.get(1);
        String to = args.get(2);
        return switch (p) {
            case "year", "years", "yy", "yyyy" -> "years_between(" + from + ", " + to + ")";
            case "month", "months", "mm" -> "months_between(" + from + ", " + to + ")";
            case "day", "days", "dd" -> "days_between(" + from + ", " + to + ")";
            default ->
                    unsupported(
                            "DATEDIFF of "
                                    + p.toUpperCase(Locale.ROOT)
                                    + ": KQL counts years, months and days",
                            part);
        };
    }

    /** The call with its {@code OVER} clause, if it has one. */
    private String window(String call, OssieExpressionParser.FunctionCallContext c) {
        var over = c.overClause();
        if (over == null) {
            return call;
        }
        StringBuilder b = new StringBuilder(call).append(" OVER (");
        boolean first = true;
        if (!over.expr().isEmpty()) {
            b.append("PARTITION ")
                    .append(over.expr().stream().map(this::t).collect(Collectors.joining(", ")));
            first = false;
        }
        if (!over.sortItem().isEmpty()) {
            if (!first) {
                b.append(" ");
            }
            // KQL has one direction for the whole ORDER of a window
            Set<Integer> directions =
                    over.sortItem().stream()
                            .map(
                                    s ->
                                            s.direction == null
                                                    ? OssieExpressionLexer.ASC
                                                    : s.direction.getType())
                            .collect(Collectors.toSet());
            if (directions.size() > 1) {
                problems.add("OVER: ASC and DESC in one ORDER BY; KQL has one direction for it");
            }
            if (over.sortItem().stream().anyMatch(s -> s.NULLS() != null)) {
                problems.add("OVER: NULLS FIRST/LAST");
            }
            b.append("ORDER ")
                    .append(
                            over.sortItem().stream()
                                    .map(s -> t(s.expr()))
                                    .collect(Collectors.joining(", ")));
            if (directions.contains(OssieExpressionLexer.DESC) && directions.size() == 1) {
                b.append(" DESC");
            }
            first = false;
        }
        if (over.frameClause() != null) {
            b.append(first ? "" : " ").append(frame(over.frameClause()));
        }
        return b.append(")").toString();
    }

    private String frame(OssieExpressionParser.FrameClauseContext f) {
        if (f.unit.getType() == OssieExpressionLexer.RANGE) {
            problems.add("OVER: a RANGE frame; KQL has ROWS frames");
        }
        var bounds = f.frameBound();
        String lower = bound(bounds.get(0));
        String upper = bounds.size() > 1 ? bound(bounds.get(1)) : "CURRENT ROW";
        return "ROWS BETWEEN " + lower + " AND " + upper;
    }

    private String bound(OssieExpressionParser.FrameBoundContext b) {
        if (b.UNBOUNDED() != null) {
            return "UNBOUNDED " + (b.PRECEDING() != null ? "PRECEDING" : "FOLLOWING");
        }
        if (b.CURRENT() != null) {
            return "CURRENT ROW";
        }
        return t(b.expr()) + (b.PRECEDING() != null ? " PRECEDING" : " FOLLOWING");
    }

    private String unsupported(String problem, ParserRuleContext at) {
        problems.add(problem);
        return at == null ? "" : at.getText();
    }

    private static String unquote(String identifier) {
        if (identifier.length() >= 2 && identifier.startsWith("\"") && identifier.endsWith("\"")) {
            return identifier.substring(1, identifier.length() - 1).replace("\"\"", "\"");
        }
        return identifier;
    }
}
