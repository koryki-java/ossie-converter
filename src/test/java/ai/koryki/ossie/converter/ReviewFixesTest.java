package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.Tables;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Table;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.OssieModel;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Fixes of the converter review: the order of defaults, keys that name metrics. */
class ReviewFixesTest {

    private static final String MODEL =
            """
            version: "0.3.0.dev0"
            name: review
            datasets:
              - name: orders
                source: orders
                primary_key: [id]
                fields:
                  - name: id
                    expression: {sql: id}
                    datatype: Integer
                metrics:
                  - name: total
                    expression: {sql: "SUM(source.amount)"}
            """;

    @Test
    void aColumnAMeasureAddsGetsItsConcept() {
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(MODEL));

        Table orders = Tables.find(c.schema(), "orders").orElseThrow();
        Column amount =
                orders.getColumns().stream()
                        .filter(x -> x.getName().equalsIgnoreCase("amount"))
                        .findFirst()
                        .orElse(null);
        assertNotNull(amount, "the measure's column: " + c.notes());
        assertNotNull(amount.getConcept(), "a column of a measure needs a concept");
    }

    @Test
    void aKeyMustNotNameAMetric() {
        OssieModel m = OssieIO.read(MODEL.replace("primary_key: [id]", "primary_key: [total]"));

        List<String> messages = OssieValidator.validate(m).stream().map(Issue::toString).toList();

        assertTrue(
                messages.stream().anyMatch(s -> s.contains("'total' is not a field")),
                messages::toString);
        assertEquals(1, messages.size(), messages::toString);
    }

    @Test
    void aQuoteInATextLiteralSurvivesIntoTheMeasures() throws Exception {
        String text;
        try (var in = ReviewFixesTest.class.getResourceAsStream("string_literals.yaml")) {
            text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(text));

        List<String> expressions =
                c.measures().getTables().stream()
                        .flatMap(t -> t.getMeasures().stream())
                        .map(m -> m.getExpression())
                        .toList();
        assertEquals(2, expressions.size(), c.notes()::toString);
        assertTrue(
                expressions.stream().anyMatch(e -> e.contains("'O\\'Brien'")),
                expressions::toString);
        assertTrue(
                expressions.stream().anyMatch(e -> e.contains("'D\\'Arcy'")),
                expressions::toString);
    }

    @Test
    void aModelMetricNameIsUsedOnce() {
        OssieModel m =
                OssieIO.read(
                        MODEL
                                + """
                                metrics:
                                  - name: n
                                    expression: {sql: "COUNT(orders.id)"}
                                  - name: N
                                    expression: {sql: "COUNT(orders.id)"}
                                """);

        List<String> messages = OssieValidator.validate(m).stream().map(Issue::toString).toList();

        assertEquals(1, messages.size(), messages::toString);
        assertTrue(messages.get(0).contains("duplicate metric name"), messages::toString);
    }
}
