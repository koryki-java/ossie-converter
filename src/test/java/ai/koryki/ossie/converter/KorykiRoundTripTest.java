package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.CatalogLoader;
import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.measure.MeasureCatalogLoader;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.OssieModel;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Catalog to Ossie to catalog, through YAML text, with the Northwind catalog. */
class KorykiRoundTripTest {

    private static final String ROOT = "/ai/koryki/databases/northwind";

    private static CatalogConversion back(OssieConversion o) {
        // through text, as a file would
        return OssieToCatalog.convert(OssieIO.read(OssieIO.toYaml(o.model())));
    }

    /** Equal, or the first differences, by path. */
    private static void same(Object expected, Object actual) {
        List<String> diffs = new java.util.ArrayList<>();
        diff("", expected, actual, diffs);
        assertTrue(
                diffs.isEmpty(),
                () ->
                        diffs.size()
                                + " differences, e.g.\n"
                                + String.join("\n", diffs.subList(0, Math.min(8, diffs.size()))));
    }

    private static void diff(String path, Object a, Object b, List<String> out) {
        if (a instanceof Map<?, ?> ma && b instanceof Map<?, ?> mb) {
            java.util.Set<Object> keys = new java.util.LinkedHashSet<>(ma.keySet());
            keys.addAll(mb.keySet());
            keys.forEach(k -> diff(path + "/" + k, ma.get(k), mb.get(k), out));
        } else if (a instanceof List<?> la && b instanceof List<?> lb && la.size() == lb.size()) {
            for (int i = 0; i < la.size(); i++) {
                Object x = la.get(i);
                String id =
                        x instanceof Map<?, ?> m && m.get("name") != null
                                ? m.get("name").toString()
                                : "" + i;
                diff(path + "[" + id + "]", x, lb.get(i), out);
            }
        } else if (!java.util.Objects.equals(a, b)) {
            String as = String.valueOf(a), bs = String.valueOf(b);
            out.add(
                    path
                            + ": "
                            + as.substring(0, Math.min(80, as.length()))
                            + " != "
                            + bs.substring(0, Math.min(80, bs.length())));
        }
    }

    /** The schema with each primary key said by its table: how it comes back, whatever said it. */
    private static Schema stated(Schema schema) {
        for (var t : schema.getTables()) {
            List<String> key = ai.koryki.catalog.Tables.primaryKey(t);
            t.setPrimaryKey(key.isEmpty() ? null : key);
        }
        return schema;
    }

    @Test
    void theSchemaComesBackAsItWas() {
        Schema schema = CatalogLoader.db(ROOT);
        Model model = CatalogLoader.model(ROOT + "/model", Locale.ENGLISH);
        OssieConversion o = CatalogToOssie.convert(schema, model);
        assertEquals(List.of(), OssieValidator.validate(o.model()));

        CatalogConversion c = back(o);
        same(KorykiStash.map(stated(schema)), KorykiStash.map(c.schema()));
    }

    @Test
    void theModelComesBackAsItWas() {
        Schema schema = CatalogLoader.db(ROOT);
        Model model = CatalogLoader.model(ROOT + "/model", Locale.ENGLISH);
        CatalogConversion c = back(CatalogToOssie.convert(schema, model));
        same(KorykiStash.map(model), KorykiStash.map(c.model()));
    }

    @Test
    void theMeasuresComeBackAsTheyWere() throws Exception {
        Schema schema = CatalogLoader.db(ROOT);
        Model model = CatalogLoader.model(ROOT + "/model", Locale.ENGLISH);
        MeasureCatalog measures;
        try (InputStream in = getClass().getResourceAsStream(ROOT + "/measures.json")) {
            measures = MeasureCatalogLoader.read(in, schema);
        }
        OssieConversion o = CatalogToOssie.convert(schema, model, measures);
        assertTrue(o.notes().stream().noneMatch(n -> n.contains("left out")), o.notes().toString());
        CatalogConversion c = back(o);
        assertEquals(
                MeasureCatalogLoader.toJson(measures), MeasureCatalogLoader.toJson(c.measures()));
    }

    @Test
    void withoutAModelTheSchemaStillComesBack() {
        Schema schema = CatalogLoader.db(ROOT);
        CatalogConversion c = back(CatalogToOssie.convert(schema, null));
        same(KorykiStash.map(stated(schema)), KorykiStash.map(c.schema()));
    }

    @Test
    void whatOssieSaysWinsOverTheStash() {
        Schema schema = CatalogLoader.db(ROOT);
        OssieModel o = CatalogToOssie.convert(schema, null).model();
        var first = o.datasets().get(0);
        var edited =
                new ai.koryki.ossie.model.Dataset(
                        first.name(),
                        first.source(),
                        first.primaryKey(),
                        first.uniqueKeys(),
                        "edited",
                        first.aiContext(),
                        first.fields(),
                        first.metrics(),
                        first.nonportableExtensions());
        var all = new java.util.ArrayList<>(o.datasets());
        all.set(0, edited);
        OssieModel changed =
                new OssieModel(
                        o.version(),
                        o.name(),
                        o.description(),
                        o.aiContext(),
                        all,
                        o.relationships(),
                        o.metrics(),
                        o.nonportableExtensions());
        Map<String, ?> unused = Map.of();
        CatalogConversion c = OssieToCatalog.convert(changed);
        assertEquals("edited", c.model().getEntities().get(0).getDescription());
    }
}
