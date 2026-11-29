package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ai.koryki.iql.DuckdbBaseDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.measure.MeasureCheck;
import ai.koryki.ossie.OssieIO;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A converted document is a catalog one can query: it loads, every entity can be fetched from,
 * every link can be followed, and the measures check against the schema.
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
        List<ConvertedQueries.Query> queries = ConvertedQueries.of(c);
        for (ConvertedQueries.Query q : queries) {
            String error = q.refused() != null ? q.refused() : run(resolver, q.kql());
            if (error != null) {
                failures.add(q.name() + ": " + error);
            }
        }
        assertEquals(List.of(), failures, file);
        assertFalse(queries.isEmpty(), file);
        MeasureCheck.check(c.schema(), c.measures());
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
