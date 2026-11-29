package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.Tables;
import ai.koryki.catalog.schema.TableIdentifier;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.OssieModel;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What a table is called, and where it is: its identity, its stored name, its qualifier. */
class TableIdentityTest {

    private static final String MODEL =
            """
            version: "0.3.0.dev0"
            name: identity
            datasets:
              - name: orders
                source: db.sales.orders
                primary_key: [id]
                fields:
                  - name: id
                    expression: {sql: id}
                    datatype: Integer
              - name: late_orders
                source: db.sales.orders
                primary_key: [id]
                fields:
                  - name: id
                    expression: {sql: id}
                    datatype: Integer
              - name: "Budget 2026"
                source: 'db."Finance Dept"."Budget 2026"'
                fields:
                  - name: amount
                    expression: {sql: amount}
                    datatype: Integer
              - name: hr_orders
                source: db.hr.orders
                primary_key: [id]
                fields:
                  - name: id
                    expression: {sql: id}
                    datatype: Integer
              - name: stock
                source: stock
                fields:
                  - name: qty
                    expression: {sql: qty}
                    datatype: Integer
            """;

    private static CatalogConversion convert() {
        return OssieToCatalog.convert(OssieIO.read(MODEL));
    }

    @Test
    void aSecondDatasetOverOneTableIsSkipped() {
        CatalogConversion c = convert();

        assertTrue(Tables.find(c.schema(), "late_orders").isEmpty());
        assertEquals(
                1,
                c.schema().getTables().stream()
                        .filter(
                                t ->
                                        Tables.identifier(t)
                                                .equals(
                                                        new TableIdentifier(
                                                                List.of("sales"), "orders")))
                        .count());
        assertTrue(
                c.notes().stream()
                        .anyMatch(n -> n.startsWith("late_orders") && n.contains("skipped")),
                c.notes()::toString);
    }

    @Test
    void theSameTableNameInTwoSchemasIsTwoTables() {
        CatalogConversion c = convert();

        assertEquals(
                List.of("sales"),
                Tables.find(c.schema(), new TableIdentifier(List.of("sales"), "orders"))
                        .orElseThrow()
                        .getQualifier());
        assertEquals(
                List.of("hr"),
                Tables.find(c.schema(), new TableIdentifier(List.of("hr"), "orders"))
                        .orElseThrow()
                        .getQualifier());
        assertEquals(
                List.of("sales"), c.model().getEntity("orders").orElseThrow().getTableQualifier());
        assertEquals(
                List.of("hr"), c.model().getEntity("hr_orders").orElseThrow().getTableQualifier());
        assertEquals("orders", c.model().getEntity("hr_orders").orElseThrow().getTable());
        assertTrue(
                c.schema().getRelations().stream()
                        .allMatch(
                                r ->
                                        Tables.find(c.schema(), Tables.startIdentifier(r))
                                                .isPresent()));
        assertEquals(
                List.of(),
                OssieValidator.validate(
                        CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model()));
    }

    @Test
    void sourcesInDifferentSchemasGetAQualifierEach() {
        CatalogConversion c = convert();

        assertNull(c.schema().getSchemaPrefix());
        assertEquals(
                List.of("sales"),
                Tables.find(c.schema(), new TableIdentifier(List.of("sales"), "orders"))
                        .orElseThrow()
                        .getQualifier());
        assertEquals(
                List.of("Finance Dept"),
                Tables.find(c.schema(), new TableIdentifier(List.of("Finance Dept"), "Budget 2026"))
                        .orElseThrow()
                        .getQualifier());
        assertEquals(List.of(), Tables.find(c.schema(), "stock").orElseThrow().getQualifier());
    }

    @Test
    void theSourceComesBackFromTheQualifierWithEachPartQuoted() {
        CatalogConversion c = convert();
        OssieModel back = CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model();

        assertEquals(List.of(), OssieValidator.validate(back));
        assertEquals("sales.orders", source(back, "orders"));
        assertEquals("\"Finance Dept\".\"Budget 2026\"", source(back, "budget_2026"));
        assertEquals("stock", source(back, "stock"));
    }

    private static String source(OssieModel m, String name) {
        return m.datasets().stream()
                .filter(d -> d.name().equals(name))
                .map(Dataset::source)
                .findFirst()
                .orElseThrow();
    }
}
