package ai.koryki.ossie.converter;

import ai.koryki.catalog.Tables;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Table;
import ai.koryki.kql.KQLReader;
import ai.koryki.measure.Measures;
import ai.koryki.measure.catalog.Measure;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.converter.OssieToCatalog.Built;
import ai.koryki.ossie.expression.NotExpressibleException;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.DataType;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.DialectExpression;
import ai.koryki.ossie.model.Metric;
import ai.koryki.ossie.model.OssieModel;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Ossie metrics to koryki measures. A measure is one aggregate expression over the columns of one
 * table, so a metric becomes one if it
 *
 * <ul>
 *   <li>calls an aggregate and no window function, and no {@code AGG()},
 *   <li>reads only plain fields of a single dataset, as {@code field} or {@code source.column} in a
 *       dataset-scoped metric and as {@code dataset.field} in a model-scoped one,
 *   <li>is accepted as an expression by the KQL parser, and
 *   <li>does not take the name of a column of the table, or of another measure of it.
 * </ul>
 *
 * A model-scoped metric of {@code AGG(dataset.metric)} calls only becomes a derived measure of the
 * first dataset it reads (see {@link #derived}).
 *
 * <p>Fields and columns are renamed as needed ({@code SUM(amount)} over a field {@code amount} of
 * column {@code o_amount} becomes {@code SUM(o_amount)}). Anything else, such as a metric across
 * datasets, stays out and is named in the notes. The {@code datatype} becomes the type family of
 * the measure's concept; the {@code description} is carried over.
 */
final class MetricsToMeasures {

    /** A call of {@code agg()}, word-bounded: {@code my_agg(} and {@code magg(} are not one. */
    private static final Pattern DERIVED = Pattern.compile("(?<![a-z_0-9])agg\\s*\\(");

    /** The dialect of a measure that Ossie's own expression language cannot say. */
    static final String KQL = "KQL";

    /** A name that can stand bare in an expression: it is folded, so only lower case is safe. */
    private static final Pattern PLAIN = Pattern.compile("[a-z_][a-z0-9_]*");

    private MetricsToMeasures() {}

    static MeasureCatalog convert(OssieModel ossie, Map<String, Built> built, List<String> notes) {
        MeasureCatalog measures = new MeasureCatalog();
        for (Dataset d : ossie.datasets()) {
            Built b = built.get(d.name().toLowerCase(Locale.ROOT));
            for (Metric m : d.metrics()) {
                if (b == null) {
                    notes.add(d.name() + "." + m.name() + ": the dataset was left out; metric too");
                } else {
                    add(measures, m, d.name() + "." + m.name(), b, scoped(b), notes, null, null);
                }
            }
        }
        for (Metric m : ossie.metrics()) {
            if (derived(measures, m, built, notes)) {
                continue;
            }
            Set<String> datasets = new HashSet<>();
            Built[] target = new Built[1];
            add(
                    measures,
                    m,
                    m.name(),
                    null,
                    parts -> {
                        if (parts.size() != 2) {
                            return null;
                        }
                        Built b = built.get(parts.get(0).toLowerCase(Locale.ROOT));
                        if (b == null) {
                            return null;
                        }
                        datasets.add(parts.get(0).toLowerCase(Locale.ROOT));
                        target[0] = b;
                        return column(b, parts.get(1));
                    },
                    notes,
                    datasets,
                    target);
        }
        return measures;
    }

    /**
     * A model-scoped metric made of {@code AGG(dataset.metric)} calls only, such as {@code
     * AGG(orders.revenue) / AGG(returns.returned)}, becomes a derived measure of the table of the
     * first dataset it reads. The metrics it reads must be measures already: the dataset-scoped
     * metrics were converted first. A metric that also aggregates fields ({@code
     * AGG(orders.revenue) / COUNT(DISTINCT customers.id)}), uses a window, or reads a metric that
     * did not become a measure (or is derived itself) is not one: left to the caller.
     *
     * @return true if the metric was handled, as a measure or as a note
     */
    private static boolean derived(
            MeasureCatalog measures, Metric m, Map<String, Built> built, List<String> notes) {
        String sql = m.expression().convertible().orElse(null);
        if (sql == null) {
            return false;
        }
        OssieExpressions.Shape shape;
        try {
            shape = OssieExpressions.shape(sql);
        } catch (RuntimeException e) {
            return false;
        }
        if (!shape.agg() || shape.windowed() || shape.aggregate()) {
            return false;
        }
        Built[] home = new Built[1];
        String[] why = new String[1];
        String mapped =
                OssieExpressions.mapReferences(
                                sql,
                                parts -> {
                                    Built b =
                                            parts.size() == 2
                                                    ? built.get(
                                                            parts.get(0).toLowerCase(Locale.ROOT))
                                                    : null;
                                    if (b == null) {
                                        why[0] =
                                                "reads something that is not a metric of a dataset";
                                        return null;
                                    }
                                    var read =
                                            Measures.find(
                                                    measures,
                                                    Tables.identifier(b.table()),
                                                    OssieToCatalog.kqlName(parts.get(1)));
                                    if (read.isEmpty()) {
                                        why[0] =
                                                parts.get(0)
                                                        + "."
                                                        + parts.get(1)
                                                        + " did not become a measure";
                                        return null;
                                    }
                                    if (DERIVED.matcher(read.get().getExpression()).find()) {
                                        why[0] = parts.get(1) + " is itself a derived measure";
                                        return null;
                                    }
                                    // the references come last first: the last call is the
                                    // first reference of the text
                                    home[0] = b;
                                    return b.entity().getName() + "." + read.get().getName();
                                })
                        .orElse(null);
        if (mapped == null) {
            notes.add(
                    m.name()
                            + ": "
                            + (why[0] != null ? why[0] : "not an expression")
                            + "; metric left out");
            return true;
        }
        String expression;
        try {
            expression = OssieExpressions.toKql(mapped);
        } catch (RuntimeException e) {
            notes.add(m.name() + ": " + reason(e) + "; metric left out");
            return true;
        }
        String problem = kqlProblem(expression);
        if (problem != null) {
            notes.add(m.name() + ": " + problem + "; metric left out");
            return true;
        }
        finish(measures, m, m.name(), home[0], expression, notes);
        return true;
    }

    /** Names in a dataset-scoped metric: {@code field}, {@code source.column}. */
    private static java.util.function.Function<List<String>, String> scoped(Built b) {
        return parts -> {
            if (parts.size() == 1) {
                return column(b, parts.get(0));
            }
            if (parts.size() == 2 && parts.get(0).equalsIgnoreCase("source")) {
                // an unquoted name is folded; whether it was quoted is not known here
                return plain(parts.get(1).toLowerCase(Locale.ROOT));
            }
            return null;
        };
    }

    private static String column(Built b, String field) {
        return plain(b.columnOfField().get(field.toLowerCase(Locale.ROOT)));
    }

    private static String plain(String column) {
        return column != null && PLAIN.matcher(column).matches() ? column : null;
    }

    private static void add(
            MeasureCatalog measures,
            Metric m,
            String where,
            Built own,
            java.util.function.Function<List<String>, String> resolver,
            List<String> notes,
            Set<String> datasets,
            Built[] target) {
        String sql = m.expression().convertible().orElse(null);
        String kql =
                m.expression().dialects().stream()
                        .filter(d -> KQL.equalsIgnoreCase(d.dialect()))
                        .map(DialectExpression::expression)
                        .findFirst()
                        .orElse(null);
        if (sql == null && kql != null && own != null) {
            // already KQL: taken as it is, for the table of the dataset
            String problem = kqlProblem(kql);
            if (problem != null) {
                notes.add(where + ": " + problem + "; metric left out");
            } else {
                finish(measures, m, where, own, kql, notes);
            }
            return;
        }
        if (sql == null) {
            notes.add(where + ": no OSSIE_SQL_2026 expression; metric left out");
            return;
        }
        OssieExpressions.Shape shape = OssieExpressions.shape(sql);
        if (shape.agg() || shape.windowed() || !shape.aggregate()) {
            notes.add(
                    where
                            + ": "
                            + (shape.agg()
                                    ? "AGG() evaluates a measure of the source"
                                    : shape.windowed()
                                            ? "a window function"
                                            : "no aggregate function")
                            + " is not a measure; metric left out");
            return;
        }
        String mappedSql = OssieExpressions.mapReferences(sql, resolver).orElse(null);
        String expression = null;
        if (mappedSql != null) {
            try {
                expression = OssieExpressions.toKql(mappedSql);
            } catch (RuntimeException e) {
                notes.add(where + ": " + reason(e) + "; metric left out");
                return;
            }
        }
        Built home = own != null ? own : target[0];
        if (expression == null || (datasets != null && datasets.size() != 1)) {
            notes.add(
                    where
                            + ": reads more than one dataset or something that is not a plain field"
                            + " of one; metric left out");
            return;
        }
        String problem = kqlProblem(expression);
        if (problem != null) {
            notes.add(where + ": " + problem + "; metric left out");
            return;
        }
        for (String column : columnsOf(expression, sql, resolver)) {
            if (home.table().getColumns().stream()
                    .noneMatch(c -> c.getName().equalsIgnoreCase(column))) {
                home.table().addColumn(new Column(column));
            }
        }
        finish(measures, m, where, home, expression, notes);
    }

    private static void finish(
            MeasureCatalog measures,
            Metric m,
            String where,
            Built home,
            String expression,
            List<String> notes) {
        Table table = home.table();
        // agg(x.name) is KQL: the name is lower case there
        String name = OssieToCatalog.kqlName(m.name());
        if (table.getColumns().stream().anyMatch(c -> c.getName().equalsIgnoreCase(name))
                || Measures.of(measures, Tables.identifier(table)).stream()
                        .anyMatch(x -> x.getName().equalsIgnoreCase(name))) {
            notes.add(
                    where
                            + ": the name is already a column or measure of '"
                            + table.getName()
                            + "'; metric left out");
            return;
        }
        Measure measure = new Measure(name, expression);
        measure.setDescription(m.description());
        if (!name.equals(m.name())) {
            notes.add(where + ": is called '" + name + "' in KQL");
        }
        if (m.datatype() != null) {
            measure.setConcept(TypeMapping.concept(m.datatype()));
        }
        restore(m, measure);
        boolean kept =
                !KorykiStash.sub(KorykiStash.read(m.nonportableExtensions()), "measure").isEmpty();
        if (!kept && m.datatype() == null) {
            // a measure from Ossie needs a type; a count and an average say theirs
            DataType derived = typeOf(expression);
            if (derived == null) {
                notes.add(where + ": no datatype and the aggregate does not say one");
            } else {
                notes.add(where + ": no datatype; taken as " + derived);
                measure.setConcept(TypeMapping.concept(derived));
            }
        }
        Measures.add(measures, Tables.identifier(table), measure);
    }

    /** The type an aggregate has whatever it reads: counts, averages and sums. */
    private static DataType typeOf(String expression) {
        String head = expression.trim().toLowerCase(Locale.ROOT);
        if (head.startsWith("count") || head.startsWith("approx_count_distinct")) {
            return DataType.INTEGER;
        }
        if (head.startsWith("avg(")
                || head.startsWith("stddev")
                || head.startsWith("var_")
                || head.startsWith("variance")
                || head.startsWith("median")
                || head.startsWith("percentile")) {
            return DataType.FLOAT;
        }
        return head.startsWith("sum(") ? DataType.DECIMAL : null;
    }

    private static List<String> columnsOf(
            String expression,
            String sql,
            java.util.function.Function<List<String>, String> resolver) {
        java.util.List<String> columns = new java.util.ArrayList<>();
        OssieExpressions.mapReferences(
                sql,
                parts -> {
                    String c = resolver.apply(parts);
                    columns.add(c);
                    return c;
                });
        return columns;
    }

    /** Puts back what {@link MeasuresToMetrics} kept of the measure. */
    private static void restore(Metric m, Measure measure) {
        Map<String, Object> stash =
                KorykiStash.sub(KorykiStash.read(m.nonportableExtensions()), "measure");
        if (stash.isEmpty()) {
            return;
        }
        Measure stashed = KorykiStash.bean(stash, Measure.class);
        measure.setLabel(stashed.getLabel());
        measure.setComment(stashed.getComment());
        measure.setConceptRef(stashed.getConceptRef());
        // The tables a measure joins have no place in an Ossie metric, whose expression reads the
        // fields of its dataset; they travel in the stash with the expression that names their aliases.
        measure.setJoins(stashed.getJoins());
        measure.setDescription(KorykiStash.restoreDescription(stash, m.description()));
        if (stashed.getConcept() != null
                && (m.datatype() == null
                        || m.datatype() == TypeMapping.dataType(stashed.getConcept()))) {
            measure.setConcept(stashed.getConcept());
        }
    }

    private static String reason(RuntimeException e) {
        return e instanceof NotExpressibleException n
                ? String.join("; ", n.problems()) + " (not expressible in KQL)"
                : "not an expression of KQL";
    }

    /** Why KQL does not take the text as an expression, or null if it does. */
    private static String kqlProblem(String expression) {
        try {
            KQLReader reader = new KQLReader("FIND t x FETCH " + expression, true);
            reader.getQuery();
            if (!reader.getPanic().isEmpty()) {
                return "not an expression of KQL";
            }
            return null;
        } catch (Exception e) {
            return "not an expression of KQL";
        }
    }
}
