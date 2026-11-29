package ai.koryki.ossie.expression;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.tree.ParseTree;

/** Parsing of Ossie expressions with the upstream {@code OssieExpression} grammar. */
public final class OssieExpressions {

    private OssieExpressions() {}

    /**
     * Parses a whole expression.
     *
     * @throws ExpressionSyntaxException if the grammar does not accept it
     */
    public static OssieExpressionParser.ExpressionContext parse(String expression) {
        List<String> errors = new ArrayList<>();
        BaseErrorListener listener =
                new BaseErrorListener() {
                    @Override
                    public void syntaxError(
                            Recognizer<?, ?> recognizer,
                            Object symbol,
                            int line,
                            int column,
                            String message,
                            RecognitionException e) {
                        errors.add(line + ":" + column + " " + message);
                    }
                };
        OssieExpressionLexer lexer = new OssieExpressionLexer(CharStreams.fromString(expression));
        lexer.removeErrorListeners();
        lexer.addErrorListener(listener);
        OssieExpressionParser parser = new OssieExpressionParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(listener);
        OssieExpressionParser.ExpressionContext tree = parser.expression();
        if (!errors.isEmpty()) {
            throw new ExpressionSyntaxException(expression, errors);
        }
        return tree;
    }

    public static boolean isValid(String expression) {
        try {
            parse(expression);
            return true;
        } catch (ExpressionSyntaxException e) {
            return false;
        }
    }

    /**
     * The name of the column if the expression is nothing but one unqualified identifier ({@code
     * customer_id}, {@code "Customer Id"}), else empty: a computed expression, a function call, a
     * literal or a qualified name. Quoted identifiers are returned unquoted.
     */
    public static Optional<String> columnName(String expression) {
        return columnRef(expression).map(Name::text);
    }

    /**
     * A name and whether it was written in double quotes. SQL folds an unquoted name and matches a
     * quoted one literally, so the two are different names when they differ in case.
     */
    public record Name(String text, boolean quoted) {}

    /** Like {@link #columnName}, but keeps whether the identifier was quoted. */
    public static Optional<Name> columnRef(String expression) {
        OssieExpressionParser.ExpressionContext tree;
        try {
            tree = parse(expression);
        } catch (ExpressionSyntaxException e) {
            return Optional.empty();
        }
        if (tree.expr() instanceof OssieExpressionParser.ValueOnlyExprContext valueOnly
                && valueOnly.valueExpr() instanceof OssieExpressionParser.PrimaryValueContext pv
                && pv.primary() instanceof OssieExpressionParser.ReferencePrimaryContext ref
                && ref.qualifiedName().identifier().size() == 1) {
            String text = ref.qualifiedName().identifier(0).getText();
            return Optional.of(new Name(unquote(text), !text.equals(unquote(text))));
        }
        return Optional.empty();
    }

    /**
     * The identifier as an expression: unchanged if it is a plain, lower-case column reference,
     * else quoted.
     */
    public static String identifier(String name) {
        // written bare, a name is folded: only an all-lower-case one comes back as it is
        if (columnName(name).filter(name::equals).isPresent()
                && name.equals(name.toLowerCase(java.util.Locale.ROOT))) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    /** The aggregate functions that make an expression a metric. */
    private static final Set<String> AGGREGATES =
            Set.of(
                    "SUM",
                    "COUNT",
                    "AVG",
                    "MIN",
                    "MAX",
                    "MEDIAN",
                    "STDDEV",
                    "STDDEV_POP",
                    "STDDEV_SAMP",
                    "VARIANCE",
                    "VAR_POP",
                    "VAR_SAMP",
                    "ANY_VALUE",
                    "APPROX_COUNT_DISTINCT",
                    "PERCENTILE_CONT",
                    "PERCENTILE_DISC");

    /**
     * What an expression calls.
     *
     * @param aggregate a known aggregate function is called
     * @param windowed a call has an {@code OVER} clause
     * @param agg the Ossie {@code AGG(...)} call, which evaluates a measure, is used
     */
    public record Shape(boolean aggregate, boolean windowed, boolean agg) {}

    public static Shape shape(String expression) {
        boolean[] found = new boolean[3];
        walk(
                parse(expression),
                node -> {
                    if (node instanceof OssieExpressionParser.FunctionCallContext call) {
                        String name =
                                unquote(call.name.getText()).toUpperCase(java.util.Locale.ROOT);
                        if (name.equals("AGG")) {
                            found[2] = true;
                        } else if (AGGREGATES.contains(name)) {
                            found[0] = true;
                        }
                        if (call.overClause() != null) {
                            found[1] = true;
                        }
                    }
                });
        return new Shape(found[0], found[1], found[2]);
    }

    /**
     * Replaces every reference to a name ({@code x}, {@code a.b}) by what {@code mapper} makes of
     * its unquoted parts; the rest of the text stays as written. Empty if the mapper returns null
     * for a reference, or if the expression does not parse.
     */
    public static Optional<String> mapReferences(
            String expression, Function<List<String>, String> mapper) {
        OssieExpressionParser.ExpressionContext tree;
        try {
            tree = parse(expression);
        } catch (ExpressionSyntaxException e) {
            return Optional.empty();
        }
        List<OssieExpressionParser.QualifiedNameContext> refs = new ArrayList<>();
        walk(
                tree,
                node -> {
                    if (node instanceof OssieExpressionParser.ReferencePrimaryContext r) {
                        refs.add(r.qualifiedName());
                    }
                });
        StringBuilder out = new StringBuilder(expression);
        // back to front, so that the offsets of the references still to do stay valid
        for (int i = refs.size() - 1; i >= 0; i--) {
            var ref = refs.get(i);
            List<String> parts =
                    ref.identifier().stream().map(id -> unquote(id.getText())).toList();
            String replacement = mapper.apply(parts);
            if (replacement == null) {
                return Optional.empty();
            }
            // ANTLR counts code points, a Java string counts chars
            int from = expression.offsetByCodePoints(0, ref.getStart().getStartIndex());
            int to = expression.offsetByCodePoints(0, ref.getStop().getStopIndex() + 1);
            out.replace(from, to, replacement);
        }
        return Optional.of(out.toString());
    }

    /**
     * The expression with its keywords and function names in lower case ({@code SUM(x)} becomes
     * {@code sum(x)}), the way KQL has them. Identifiers, literals and the rest stay as written.
     */
    public static String lowerKeywords(String expression) {
        OssieExpressionParser.ExpressionContext tree = parse(expression);
        List<org.antlr.v4.runtime.Token> tokens = new ArrayList<>();
        walk(
                tree,
                node -> {
                    if (node instanceof OssieExpressionParser.FunctionCallContext call) {
                        tokens.add(call.name.getStart());
                    } else if (node instanceof org.antlr.v4.runtime.tree.TerminalNode t) {
                        org.antlr.v4.runtime.Token token = t.getSymbol();
                        if (token.getType() != OssieExpressionLexer.IDENTIFIER
                                && token.getType() != org.antlr.v4.runtime.Token.EOF
                                && token.getText().matches("[A-Za-z_]+")) {
                            tokens.add(token);
                        }
                    }
                });
        StringBuilder out = new StringBuilder(expression);
        tokens.stream()
                .sorted((a, b) -> Integer.compare(b.getStartIndex(), a.getStartIndex()))
                .forEach(
                        token -> {
                            int from = expression.offsetByCodePoints(0, token.getStartIndex());
                            int to = expression.offsetByCodePoints(0, token.getStopIndex() + 1);
                            out.replace(
                                    from, to, token.getText().toLowerCase(java.util.Locale.ROOT));
                        });
        return out.toString();
    }

    /**
     * The expression as KQL writes it, see {@link OssieToKql}.
     *
     * @throws ExpressionSyntaxException if the grammar does not accept the expression
     * @throws NotExpressibleException if KQL cannot say it
     */
    public static String toKql(String expression) {
        OssieToKql.Result result = OssieToKql.translate(expression);
        if (!result.ok()) {
            throw new NotExpressibleException(expression, result.problems());
        }
        return result.kql();
    }

    private static void walk(ParseTree node, java.util.function.Consumer<ParseTree> visitor) {
        visitor.accept(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            walk(node.getChild(i), visitor);
        }
    }

    /** Splits a dotted name at the dots outside double quotes, and unquotes the parts. */
    public static List<String> splitName(String dotted) {
        return splitParts(dotted).stream().map(Name::text).toList();
    }

    /** Like {@link #splitName}, but each part says whether it was quoted. */
    public static List<Name> splitParts(String dotted) {
        List<Name> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        boolean quoted = false;
        boolean wasQuoted = false;
        for (int i = 0; i < dotted.length(); i++) {
            char c = dotted.charAt(i);
            if (c == '"') {
                wasQuoted = true;
                if (quoted && i + 1 < dotted.length() && dotted.charAt(i + 1) == '"') {
                    part.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == '.' && !quoted) {
                parts.add(new Name(part.toString(), wasQuoted));
                part.setLength(0);
                wasQuoted = false;
            } else {
                part.append(c);
            }
        }
        parts.add(new Name(part.toString(), wasQuoted));
        return parts;
    }

    private static String unquote(String identifier) {
        if (identifier.length() >= 2 && identifier.startsWith("\"") && identifier.endsWith("\"")) {
            return identifier.substring(1, identifier.length() - 1).replace("\"\"", "\"");
        }
        return identifier;
    }
}
