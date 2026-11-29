package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.catalog.schema.Table;
import ai.koryki.measure.Measures;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.OssieModel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ConverterTest {

    static Stream<String> examples() {
        return Stream.of(
                "tpcds_semantic_model.yaml",
                "flights.semantic_model.yaml",
                "sap_business_partner.semantic_model.yaml",
                // apache/ossie compliance/query/scott
                "scott_model.ossie.yaml",
                // apache/ossie examples
                "upstream_minimal.yaml",
                "upstream_renamed_fields.yaml");
    }

    private static OssieModel example(String file) throws IOException {
        try (InputStream in = ConverterTest.class.getResourceAsStream(file)) {
            return OssieIO.read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @ParameterizedTest
    @MethodSource("examples")
    void upstreamExamplesAreValid(String file) throws IOException {
        OssieModel m = example(file);
        assertEquals(List.of(), OssieValidator.validate(m));
    }

    @ParameterizedTest
    @MethodSource("examples")
    void upstreamExamplesSurviveYamlAndJson(String file) throws IOException {
        OssieModel m = example(file);
        assertEquals(m, OssieIO.read(OssieIO.toYaml(m)));
        assertEquals(m, OssieIO.read(OssieIO.toJson(m)));
    }

    @ParameterizedTest
    @MethodSource("examples")
    void upstreamExamplesBecomeACatalogAndComeBack(String file) throws IOException {
        OssieModel m = example(file);
        CatalogConversion c = OssieToCatalog.convert(m);
        assertEquals(m.datasets().size(), c.schema().getTables().size() + skipped(c));
        assertEquals(c.schema().getTables().size(), c.model().getEntities().size());

        OssieModel back = CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model();
        assertEquals(List.of(), OssieValidator.validate(back));
        for (Dataset d : back.datasets()) {
            Dataset original = m.dataset(d.name()).orElseThrow();
            if (c.schema().getSchemaPrefix() != null) {
                // a name without quotes is folded, and a database in front of the schema is
                // the connection's: what is left is the end of the source
                assertTrue(
                        original.source().toLowerCase().endsWith(d.source().toLowerCase()),
                        d.source());
            } else {
                // sources in different schemas: the catalog has one prefix, so only the table stays
                assertTrue(original.source().endsWith(d.source()), d.source());
                assertTrue(c.notes().stream().anyMatch(n -> n.contains("different qualifiers")));
            }
            assertEquals(
                    original.primaryKey().stream().map(String::toLowerCase).toList(),
                    d.primaryKey().stream().map(String::toLowerCase).toList(),
                    d.name());
            assertEquals(original.description(), d.description());
        }
    }

    private static int skipped(CatalogConversion c) {
        return (int) c.notes().stream().filter(n -> n.contains("dataset skipped")).count();
    }

    @Test
    void tpcdsInDetail() throws IOException {
        CatalogConversion c = OssieToCatalog.convert(example("tpcds_semantic_model.yaml"));
        Schema schema = c.schema();
        assertEquals("public", schema.getSchemaPrefix());
        Table sales = schema.getTable("store_sales").orElseThrow();
        assertEquals(
                1,
                sales.getColumns().stream()
                        .filter(x -> x.getName().equals("ss_item_sk"))
                        .findFirst()
                        .map(Column::getPkPos)
                        .orElseThrow());
        assertEquals(
                2,
                sales.getColumns().stream()
                        .filter(x -> x.getName().equals("ss_ticket_number"))
                        .findFirst()
                        .map(Column::getPkPos)
                        .orElseThrow());
        assertFalse(schema.getRelations().isEmpty());
        Relation r = schema.getRelations().get(0);
        assertTrue(schema.getTable(r.getStartTable()).isPresent());
        assertTrue(schema.getTable(r.getEndTable()).isPresent());
        assertEquals(r.getStartColumns().size(), r.getEndColumns().size());
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("metric")), c.notes().toString());
    }

    @Test
    void fieldNameAndColumnMayDiffer() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: customers
                            source: crm.cust
                            primary_key: [id]
                            fields:
                              - name: id
                                expression: {sql: cust_id}
                              - name: full_name
                                expression: {sql: first_name || ' ' || last_name}
                        """);
        CatalogConversion c = OssieToCatalog.convert(m);
        Table t = c.schema().getTable("cust").orElseThrow();
        assertEquals(List.of("cust_id"), t.getColumns().stream().map(Column::getName).toList());
        Entity e = c.model().getEntity("customers").orElseThrow();
        assertEquals("cust_id", e.getAttribute("id").orElseThrow().getColumn());
        assertTrue(c.notes().get(0).contains("full_name"));

        OssieModel back = CatalogToOssie.convert(c.schema(), c.model()).model();
        assertEquals("crm.cust", back.datasets().get(0).source());
        assertEquals("cust_id", back.datasets().get(0).fields().get(0).expression().sql());
        assertEquals(List.of("id"), back.datasets().get(0).primaryKey());
    }

    @Test
    void relationDetailsSurviveTheRoundTripAsAnExtension() {
        Schema s = new Schema("shop");
        Table a = new Table("a");
        Column id = new Column("Order Id");
        id.setPkPos(1);
        a.addColumn(id);
        a.addColumn(new Column("b_id"));
        Table b = new Table("b");
        b.addColumn(new Column("id"));
        s.addTable(a);
        s.addTable(b);
        Relation r = new Relation("a_b");
        r.setStartTable("a");
        r.setEndTable("b");
        r.addStartColumn("b_id");
        r.addEndColumn("id");
        r.setCondition("a.x > b.y");
        r.setSymmetric(true);
        s.addRelation(r);

        OssieConversion o = CatalogToOssie.convert(s, null);
        assertEquals(List.of(), OssieValidator.validate(o.model()));
        assertEquals(
                "\"Order Id\"", o.model().datasets().get(0).fields().get(0).expression().sql());
        assertEquals(List.of("Order Id"), o.model().datasets().get(0).primaryKey());

        Relation back =
                OssieToCatalog.convert(OssieIO.read(OssieIO.toYaml(o.model())))
                        .schema()
                        .getRelation("a_b")
                        .orElseThrow();
        assertEquals("a.x > b.y", back.getCondition());
        assertTrue(back.isSymmetric());
        assertEquals(List.of("b_id"), back.getStartColumns());
    }

    @Test
    void theValidatorFindsWhatTheSchemaCannot() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: a
                            source: t
                            primary_key: [nope]
                            fields:
                              - name: x
                                expression: {sql: "x +"}
                              - name: X
                                expression: {sql: x}
                        relationships:
                          - name: r
                            from: a
                            to: missing
                            from_columns: [x]
                            to_columns: [y, z]
                        """);
        List<String> messages = OssieValidator.validate(m).stream().map(Issue::toString).toList();
        assertTrue(
                messages.stream().anyMatch(s -> s.contains("fields[x].expression")),
                messages.toString());
        assertTrue(messages.stream().anyMatch(s -> s.contains("duplicate field")));
        assertTrue(messages.stream().anyMatch(s -> s.contains("'nope'")));
        assertTrue(messages.stream().anyMatch(s -> s.contains("unknown dataset 'missing'")));
        assertTrue(messages.stream().anyMatch(s -> s.contains("equally long")));
        assertThrows(IllegalArgumentException.class, () -> OssieToCatalog.convert(m));
    }

    @Test
    void aQuerySourceIsNotATable() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: q
                            source: SELECT 1 AS x
                            fields:
                              - name: x
                                expression: {sql: x}
                        """);
        CatalogConversion c = OssieToCatalog.convert(m);
        assertTrue(c.schema().getTables().isEmpty());
        assertTrue(c.notes().get(0).contains("query"));
    }

    @Test
    void metricsOfOneDatasetBecomeMeasures() throws IOException {
        CatalogConversion c = OssieToCatalog.convert(example("tpcds_semantic_model.yaml"));
        // dataset-scoped
        var quantity = Measures.find(c.measures(), "store_sales", "total_quantity").orElseThrow();
        assertEquals("sum(ss_quantity)", quantity.getExpression());
        assertEquals("INTEGER", quantity.getConcept().getTypeFamily());
        // model-scoped, over one dataset: dataset.field becomes the column
        var sales = Measures.find(c.measures(), "store_sales", "total_sales").orElseThrow();
        assertEquals("sum(ss_ext_sales_price)", sales.getExpression());
        assertEquals("DECIMAL", sales.getConcept().getTypeFamily());
        // across datasets: not a measure
        assertTrue(Measures.find(c.measures(), "store_sales", "customer_lifetime_value").isEmpty());
        assertTrue(
                c.notes().stream().anyMatch(n -> n.startsWith("customer_lifetime_value")),
                c.notes().toString());
        // what is kept is a valid measure catalog of the schema
        ai.koryki.measure.MeasureCheck.check(c.schema(), c.measures());
    }

    @Test
    void measuresComeBackAsMetrics() throws IOException {
        CatalogConversion c = OssieToCatalog.convert(example("tpcds_semantic_model.yaml"));
        OssieConversion o = CatalogToOssie.convert(c.schema(), c.model(), c.measures());
        assertEquals(List.of(), OssieValidator.validate(o.model()));
        var metric =
                o.model().dataset("store_sales").orElseThrow().metrics().stream()
                        .filter(m -> m.name().equals("total_quantity"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("sum(ss_quantity)", metric.expression().sql());
        assertEquals(ai.koryki.ossie.model.DataType.INTEGER, metric.datatype());
    }

    @Test
    void metricsInOssiesNamesBecomeMeasuresInKorykisNames() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: orders
                            source: s.o
                            fields:
                              - name: amount
                                expression: {sql: o_amount}
                              - name: customer_id
                                expression: {sql: o_customer}
                              - name: status
                                expression: {sql: o_status}
                            metrics:
                              - name: spread
                                expression: {sql: STDDEV(amount)}
                              - name: buyers
                                expression: {sql: COUNT(DISTINCT customer_id)}
                              - name: done
                                expression: {sql: "SUM(amount) FILTER (WHERE status = 'done')"}
                              - name: filled
                                expression: {sql: COUNT(*) FILTER (WHERE status = 'done')}
                              - name: typical
                                expression: {sql: PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY amount)}
                              - name: bucketed
                                expression: {sql: "SUM(CASE WHEN status = 'done' THEN amount ELSE 0 END)"}
                              - name: unsure
                                expression: {sql: ANY_VALUE(amount)}
                        """);
        CatalogConversion c = OssieToCatalog.convert(m);
        java.util.function.Function<String, String> kql =
                name -> Measures.find(c.measures(), "o", name).orElseThrow().getExpression();
        assertEquals("stddev_samp(o_amount)", kql.apply("spread"));
        assertEquals("count_distinct(o_customer)", kql.apply("buyers"));
        assertEquals("sum(case(o_status = 'done', o_amount))", kql.apply("done"));
        assertEquals("count(case(o_status = 'done', 1))", kql.apply("filled"));
        assertEquals("quantile_cont(0.5, o_amount)", kql.apply("typical"));
        assertEquals("sum(case(o_status = 'done', o_amount, 0))", kql.apply("bucketed"));
        // koryki has no ANY_VALUE: left out, and the note says why
        assertTrue(Measures.find(c.measures(), "o", "unsure").isEmpty());
        assertTrue(
                c.notes().stream()
                        .anyMatch(n -> n.startsWith("orders.unsure") && n.contains("ANY_VALUE")),
                c.notes().toString());
    }

    @Test
    void aMetricOfAggCallsBecomesADerivedMeasure() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: orders
                            source: s.o
                            fields:
                              - name: amount
                                expression: {sql: o_amount}
                              - name: customer_id
                                expression: {sql: o_customer}
                            metrics:
                              - name: revenue
                                expression: {sql: SUM(amount)}
                          - name: returns
                            source: s.r
                            fields:
                              - name: amount
                                expression: {sql: r_amount}
                            metrics:
                              - name: returned
                                expression: {sql: SUM(amount)}
                        metrics:
                          - name: net
                            expression: {sql: AGG(orders.revenue) - AGG(returns.returned)}
                          - name: per_customer
                            expression: {sql: AGG(orders.revenue) / COUNT(DISTINCT orders.customer_id)}
                          - name: of_net
                            expression: {sql: AGG(orders.net) * 2}
                        """);
        CatalogConversion c = OssieToCatalog.convert(m);
        assertTrue(Measures.find(c.measures(), "o", "net").isPresent(), c.notes().toString());
        assertEquals(
                "agg(orders.revenue) - agg(returns.returned)",
                Measures.find(c.measures(), "o", "net").orElseThrow().getExpression());
        // a metric that also aggregates a field, and one that reads a metric that is no measure
        assertTrue(Measures.find(c.measures(), "o", "per_customer").isEmpty());
        assertTrue(Measures.find(c.measures(), "o", "of_net").isEmpty());
        assertTrue(c.notes().stream().anyMatch(n -> n.startsWith("of_net")), c.notes().toString());
        ai.koryki.measure.MeasureCheck.check(c.schema(), c.measures());
    }

    @Test
    void sourceColumnsFieldRenamesAndRefusals() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: orders
                            source: s.o
                            fields:
                              - name: amount
                                expression: {sql: o_amount}
                            metrics:
                              - name: revenue
                                expression: {sql: SUM(amount) + SUM(source.o_tax)}
                              - name: rank
                                expression: {sql: RANK() OVER (ORDER BY amount)}
                              - name: plain
                                expression: {sql: amount}
                              - name: o_amount
                                expression: {sql: SUM(amount)}
                        """);
        CatalogConversion c = OssieToCatalog.convert(m);
        assertEquals(
                "sum(o_amount) + sum(o_tax)",
                Measures.find(c.measures(), "o", "revenue").orElseThrow().getExpression());
        // o_tax is a column of the table, though no field exposes it
        assertTrue(
                c.schema().getTable("o").orElseThrow().getColumns().stream()
                        .anyMatch(col -> col.getName().equals("o_tax")));
        assertEquals(1, Measures.of(c.measures(), "o").size());
        // the three metrics left out, the column without a datatype taken as TEXT, and the
        // measure without one as DECIMAL
        assertEquals(5, c.notes().size(), c.notes().toString());

        OssieModel back = CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model();
        assertEquals(
                "sum(amount) + sum(o_tax)",
                back.datasets().get(0).metrics().get(0).expression().sql());
    }

    @ParameterizedTest
    @MethodSource("examples")
    void fieldDataTypesSurviveTheCatalog(String file) throws IOException {
        OssieModel m = example(file);
        CatalogConversion c = OssieToCatalog.convert(m);
        OssieModel back = CatalogToOssie.convert(c.schema(), c.model(), c.measures()).model();
        for (Dataset d : m.datasets()) {
            Dataset b = back.dataset(d.name()).orElse(null);
            for (var f : d.fields()) {
                if (f.datatype() == null
                        || b == null
                        || b.fields().stream().noneMatch(x -> x.name().equals(f.name()))) {
                    continue; // a computed field, or one of a dataset that was left out
                }
                var g =
                        b.fields().stream()
                                .filter(x -> x.name().equals(f.name()))
                                .findFirst()
                                .get();
                assertEquals(f.datatype(), g.datatype(), d.name() + "." + f.name());
            }
        }
    }

    @Test
    void theTypeIsTheTypeFamilyOfTheConcept() {
        OssieModel m =
                OssieIO.read(
                        """
                        version: 0.3.0.dev0
                        name: m
                        datasets:
                          - name: t
                            source: s.t
                            fields:
                              - {name: a, expression: {sql: a}, datatype: Decimal}
                              - {name: b, expression: {sql: b}, datatype: DateTimeTz}
                              - {name: c, expression: {sql: c}, datatype: DateTime}
                              - {name: d, expression: {sql: d}, datatype: Opaque}
                              - {name: e, expression: {sql: e}}
                        """);
        Table t = OssieToCatalog.convert(m).schema().getTable("t").orElseThrow();
        var byName =
                t.getColumns().stream()
                        .collect(java.util.stream.Collectors.toMap(Column::getName, x -> x));
        assertEquals("DECIMAL", byName.get("a").getConcept().getTypeFamily());
        assertEquals("TIMESTAMP", byName.get("b").getConcept().getTypeFamily());
        assertEquals("INSTANT", byName.get("b").getConcept().getTypeEncoding());
        assertEquals("TIMESTAMP", byName.get("c").getConcept().getTypeFamily());
        assertEquals(null, byName.get("c").getConcept().getTypeEncoding());
        // no type to say, but a column needs a concept: TEXT, with its physical type
        assertEquals("TEXT", byName.get("d").getConcept().getTypeFamily());
        assertEquals("TEXT", byName.get("e").getConcept().getTypeFamily());
        assertEquals("VARCHAR", byName.get("e").getConcept().getDialectType());
        assertEquals("DECIMAL(38,9)", byName.get("a").getConcept().getDialectType());
    }
}
