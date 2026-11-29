package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.iql.DuckdbBaseDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.measure.MeasureCheck;
import ai.koryki.measure.Measures;
import ai.koryki.measure.catalog.Measure;
import ai.koryki.measure.generator.AggRewriter;
import ai.koryki.measure.generator.Rewritten;
import ai.koryki.ossie.OssieIO;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A converted document is a catalog one can query: it loads, every entity can be fetched from, every
 * link can be followed, and the measures check against the schema.
 */
class ExecutableCatalogTest {

    @ParameterizedTest
    @MethodSource("ai.koryki.ossie.converter.ConverterTest#examples")
    void aConvertedDocumentCanBeQueried(String file) throws IOException {
        String text;
        try (InputStream in = ConverterTest.class.getResourceAsStream(file)) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(text));
        LinkResolver resolver = new LinkResolver(Locale.ENGLISH, c.schema(), c.model());

        List<String> failures = new ArrayList<>();
        int queries = 0;
        for (Entity e : c.model().getEntities()) {
            String fetch =
                    e.getAttributes().stream()
                            .limit(5)
                            .map(a -> "x." + a.getName())
                            .collect(Collectors.joining(", "));
            queries++;
            String error = run(resolver, "FIND " + e.getName() + " x FETCH " + fetch);
            if (error != null) {
                failures.add(e.getName() + ": " + error);
            }
        }
        for (Relation r : c.schema().getRelations()) {
            Entity from = entityOf(c, r.getStartTable());
            Entity to = entityOf(c, r.getEndTable());
            String link = linkOf(c, r.getName());
            queries++;
            String error =
                    run(
                            resolver,
                            "FIND "
                                    + from.getName()
                                    + " a, VIA "
                                    + link
                                    + " "
                                    + to.getName()
                                    + " b FETCH a."
                                    + from.getAttributes().get(0).getName()
                                    + ", b."
                                    + to.getAttributes().get(0).getName());
            if (error != null) {
                failures.add("link " + link + ": " + error);
            }
        }
        AggRewriter rewriter = new AggRewriter(c.schema(), c.model(), c.measures());
        for (Entity e : c.model().getEntities()) {
            for (Measure m : Measures.of(c.measures(), e.getTable())) {
                String kql = "FIND " + e.getName() + " x FETCH agg(x." + m.getName() + ") m";
                Rewritten r = rewriter.rewrite(kql);
                queries++;
                String error =
                        r.ok() ? run(resolver, r.kql()) : "refused: " + r.violations();
                if (error != null) {
                    failures.add("measure " + e.getName() + "." + m.getName() + ": " + error);
                }
            }
        }
        assertEquals(List.of(), failures, file);
        assertFalse(queries == 0, file);
        MeasureCheck.check(c.schema(), c.measures());
    }

    private static Entity entityOf(CatalogConversion c, String table) {
        return c.model().getEntities().stream()
                .filter(e -> table.equals(e.getTable()))
                .findFirst()
                .orElseThrow();
    }

    private static String linkOf(CatalogConversion c, String relation) {
        return c.model().getLinks().stream()
                .filter(l -> l.getRelations().contains(relation))
                .map(ai.koryki.catalog.domain.Link::getName)
                .findFirst()
                .orElseThrow();
    }

    private static String run(LinkResolver resolver, String kql) {
        try {
            KQLTranspiler t = KQLTranspiler.builder(kql, resolver).build();
            t.getSql(new SqlQueryRenderer(DuckdbBaseDialect.INSTANCE, ZoneId.of("UTC")));
            return t.warnings().isEmpty() ? null : "warnings " + t.warnings();
        } catch (Exception ex) {
            return String.valueOf(ex.getMessage());
        }
    }
}
