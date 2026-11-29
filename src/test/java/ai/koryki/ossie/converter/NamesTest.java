package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.Tables;
import ai.koryki.catalog.domain.Attribute;
import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Concept;
import ai.koryki.catalog.schema.Table;
import ai.koryki.iql.DuckdbBaseDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.ossie.OssieIO;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * KQL has lower-case names only; the database has its own spelling. Ossie's names follow SQL: no
 * quotes, no case.
 */
class NamesTest {

    private static final String MODEL =
            """
            version: "0.3.0.dev0"
            name: names
            datasets:
              - name: RUNWAY
                source: DATABASE.SCHEMA.RUNWAYS
                primary_key: [RUNWAY_ID]
                fields:
                  - name: RUNWAY_ID
                    expression: {sql: RUNWAY_ID}
                    datatype: Integer
                  - name: Order Date
                    expression: {sql: '"Order Date"'}
                  - name: ORDER_DATE
                    expression: {sql: order_date}
              - name: "Umsatz 2026"
                source: 'DATABASE.SCHEMA."Umsatz 2026"'
                fields:
                  - name: Betrag
                    expression: {sql: '"Betrag"'}
            relationships:
              - name: "FK-RUNWAY"
                from: "Umsatz 2026"
                to: RUNWAY
                from_columns: [Betrag]
                to_columns: [RUNWAY_ID]
            """;

    private static CatalogConversion convert() {
        return OssieToCatalog.convert(OssieIO.read(MODEL));
    }

    @Test
    void kqlNamesAreLowerCaseIdentifiers() {
        CatalogConversion c = convert();
        Entity runway = c.model().getEntities().get(0);
        assertEquals("runway", runway.getName());
        assertEquals(
                List.of("runway_id", "order_date", "order_date_2"),
                runway.getAttributes().stream().map(Attribute::getName).toList());
        assertEquals("umsatz_2026", c.model().getEntities().get(1).getName());
        assertEquals("fk_runway", c.model().getLinks().get(0).getName());
        assertTrue(
                c.notes().stream().anyMatch(n -> n.contains("'order_date_2'")),
                c.notes()::toString);
    }

    @Test
    void anUnquotedNameIsStoredInLowerCase() {
        CatalogConversion c = convert();
        Table runways = Tables.find(c.schema(), "runways").orElseThrow();
        assertEquals("runways", c.model().getEntities().get(0).getTable());
        assertEquals(
                List.of("runway_id", "Order Date", "order_date"),
                runways.getColumns().stream().map(Column::getName).toList());
        assertEquals("schema", c.schema().getSchemaPrefix());
    }

    @Test
    void aQuotedNameKeepsItsCase() {
        CatalogConversion c = convert();
        Entity umsatz = c.model().getEntities().get(1);
        assertEquals("Umsatz 2026", umsatz.getTable());
        assertEquals("Betrag", umsatz.getAttributes().get(0).getColumn());
        assertEquals(
                "Order Date", c.model().getEntities().get(0).getAttributes().get(1).getColumn());
        // the lower-case column has the KQL name of its field, plus a number: it is named
        assertEquals(
                "order_date", c.model().getEntities().get(0).getAttributes().get(2).getColumn());
    }

    /** The names meet the renderer: bare where the database folds, quoted where it matches. */
    @Test
    void theRendererQuotesWhatNeedsIt() {
        CatalogConversion c = convert();
        for (Table t : c.schema().getTables()) {
            for (Column col : t.getColumns()) {
                Concept k = new Concept();
                k.setTypeFamily("TEXT");
                k.setDialectType("VARCHAR");
                col.setConcept(k);
            }
        }
        LinkResolver resolver = new LinkResolver(Locale.ENGLISH, c.schema(), c.model());
        String sql =
                KQLTranspiler.builder(
                                "FIND umsatz_2026 u, VIA fk_runway runway r"
                                        + " FETCH r.runway_id, r.order_date_2, u.betrag",
                                resolver)
                        .build()
                        .getSql(new SqlQueryRenderer(DuckdbBaseDialect.INSTANCE, ZoneId.of("UTC")));
        assertTrue(sql.contains("runways r"), sql);
        assertTrue(sql.contains("\"Umsatz 2026\" u"), sql);
        assertTrue(sql.contains("u.\"Betrag\""), sql);
        assertTrue(sql.contains("r.runway_id"), sql);
        assertTrue(sql.contains("r.order_date"), sql);
        assertTrue(sql.contains("schema.runways r"), sql);
        assertTrue(sql.contains("schema.\"Umsatz 2026\" u"), sql);
    }

    @Test
    void theNamesComeBack() {
        CatalogConversion c = convert();
        var back = CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model();
        var umsatz = back.dataset("umsatz_2026").orElseThrow();
        assertEquals("schema.\"Umsatz 2026\"", umsatz.source());
        assertEquals("\"Betrag\"", umsatz.fields().get(0).expression().sql());
        assertEquals("schema.runways", back.dataset("runway").orElseThrow().source());
    }
}
