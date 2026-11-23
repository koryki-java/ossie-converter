package ai.koryki.ossie.converter;

import ai.koryki.catalog.schema.Concept;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.measure.catalog.Measure;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.DataType;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.DialectExpression;
import ai.koryki.ossie.model.Expression;
import ai.koryki.ossie.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Koryki measures to dataset-scoped Ossie metrics: the inverse of {@link MetricsToMeasures}. The
 * columns of the expression become the fields that expose them; a measure that reads a column no
 * field exposes writes it as {@code source.column}. The type family of the concept becomes the
 * {@code datatype}. A measure whose expression is not an Ossie expression, or whose name is that of
 * a field, is left out and named in the notes.
 */
final class MeasuresToMetrics {

    private MeasuresToMetrics() {}

    static List<Metric> convert(
            Dataset dataset,
            List<Measure> measures,
            Map<String, String> fieldOfColumn,
            Schema schema,
            List<String> notes) {
        List<Metric> metrics = new ArrayList<>();
        for (Measure m : measures) {
            String where = dataset.name() + "." + m.getName();
            if (dataset.fields().stream().anyMatch(f -> f.name().equalsIgnoreCase(m.getName()))) {
                notes.add(where + ": the name is that of a field; measure left out");
                continue;
            }
            String expression =
                    OssieExpressions.mapReferences(
                                    m.getExpression(),
                                    parts ->
                                            parts.size() != 1
                                                    ? null
                                                    : fieldOfColumn.containsKey(key(parts.get(0)))
                                                            ? OssieExpressions.identifier(
                                                                    fieldOfColumn.get(
                                                                            key(parts.get(0))))
                                                            : "source."
                                                                    + OssieExpressions.identifier(
                                                                            parts.get(0)))
                            .orElse(null);
            // KQL that Ossie cannot express stays as it is, as an expression of its own dialect
            Expression written =
                    expression != null
                            ? Expression.of(expression)
                            : new Expression(
                                    null,
                                    List.of(
                                            new DialectExpression(
                                                    MetricsToMeasures.KQL, m.getExpression())));
            String description = first(m.getDescription(), m.getComment(), m.getLabel());
            Map<String, Object> stash = KorykiStash.map(m, "name", "expression");
            KorykiStash.describe(stash, m.getDescription(), description);
            Map<String, Object> concept = KorykiStash.sub(stash, "concept");
            DataType type = dataType(m, schema);
            // a concept of nothing but the type family is what the datatype says again
            if (concept.size() == 1
                    && type != null
                    && concept.get("typeFamily").equals(MetricsToMeasures.typeFamily(type))) {
                stash.remove("concept");
            }
            metrics.add(
                    new Metric(
                            m.getName(),
                            written,
                            description,
                            type,
                            null,
                            KorykiStash.write(
                                    stash.isEmpty() ? Map.of() : Map.of("measure", stash))));
        }
        return metrics;
    }

    private static DataType dataType(Measure m, Schema schema) {
        Concept concept = m.getConcept();
        if (concept == null && m.getConceptRef() != null && schema.getConcepts() != null) {
            concept = schema.getConcepts().get(m.getConceptRef());
        }
        if (concept == null || concept.getTypeFamily() == null) {
            return null;
        }
        return switch (concept.getTypeFamily()) {
            case "TEXT" -> DataType.STRING;
            case "INTEGER" -> DataType.INTEGER;
            case "DECIMAL" -> DataType.DECIMAL;
            case "FLOAT" -> DataType.FLOAT;
            case "BOOLEAN" -> DataType.BOOLEAN;
            case "DATE" -> DataType.DATE;
            case "TIME" -> DataType.TIME;
            case "TIMESTAMP" -> DataType.DATE_TIME;
            default -> null;
        };
    }

    private static String first(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c;
            }
        }
        return null;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
