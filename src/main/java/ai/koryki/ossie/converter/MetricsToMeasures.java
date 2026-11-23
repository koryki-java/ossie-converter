package ai.koryki.ossie.converter;

import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Concept;
import ai.koryki.catalog.schema.Table;
import ai.koryki.kql.KQLReader;
import ai.koryki.measure.catalog.Measure;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.converter.OssieToCatalog.Built;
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
 * Fields and columns are renamed as needed ({@code SUM(amount)} over a field {@code amount} of
 * column {@code o_amount} becomes {@code SUM(o_amount)}). Anything else, such as a metric across
 * datasets, stays out and is named in the notes. The {@code datatype} becomes the type family of
 * the measure's concept; the {@code description} is carried over.
 */
final class MetricsToMeasures {

    /** The dialect of a measure that Ossie's own expression language cannot say. */
    static final String KQL = "KQL";

    private static final Pattern PLAIN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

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

    /** Names in a dataset-scoped metric: {@code field}, {@code source.column}. */
    private static java.util.function.Function<List<String>, String> scoped(Built b) {
        return parts -> {
            if (parts.size() == 1) {
                return column(b, parts.get(0));
            }
            if (parts.size() == 2 && parts.get(0).equalsIgnoreCase("source")) {
                return plain(parts.get(1));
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
        String sql = m.expression().portable().orElse(null);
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
        String expression =
                OssieExpressions.mapReferences(sql, resolver)
                        .map(OssieExpressions::lowerKeywords)
                        .orElse(null);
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
        if (table.getColumns().stream().anyMatch(c -> c.getName().equalsIgnoreCase(m.name()))
                || measures.measuresOf(table.getName()).stream()
                        .anyMatch(x -> x.getName().equalsIgnoreCase(m.name()))) {
            notes.add(
                    where
                            + ": the name is already a column or measure of '"
                            + table.getName()
                            + "'; metric left out");
            return;
        }
        Measure measure = new Measure(m.name(), expression);
        measure.setDescription(m.description());
        if (m.datatype() != null && typeFamily(m.datatype()) != null) {
            Concept concept = new Concept();
            concept.setTypeFamily(typeFamily(m.datatype()));
            measure.setConcept(concept);
        }
        restore(m, measure);
        measures.add(table.getName(), measure);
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
        measure.setDescription(KorykiStash.restoreDescription(stash, m.description()));
        String family = m.datatype() == null ? null : typeFamily(m.datatype());
        if (stashed.getConcept() != null
                && (family == null || family.equals(stashed.getConcept().getTypeFamily()))) {
            measure.setConcept(stashed.getConcept());
        }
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

    static String typeFamily(DataType type) {
        return switch (type) {
            case STRING -> "TEXT";
            case INTEGER -> "INTEGER";
            case DECIMAL -> "DECIMAL";
            case FLOAT -> "FLOAT";
            case BOOLEAN -> "BOOLEAN";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATE_TIME, DATE_TIME_TZ -> "TIMESTAMP";
            case OPAQUE -> null;
        };
    }
}
