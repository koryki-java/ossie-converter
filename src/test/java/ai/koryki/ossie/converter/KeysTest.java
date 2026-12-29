package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.TableKeys;
import ai.koryki.catalog.Tables;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Index;
import ai.koryki.catalog.schema.IndexKey;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.catalog.schema.Table;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.OssieModel;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The keys of a table and of a dataset, in both directions. */
class KeysTest {

    private static final String MODEL =
            """
            version: 0.3.0.dev0
            name: m
            datasets:
              - name: customers
                source: crm.cust
                primary_key: [id]
                unique_keys:
                  - [mail]
                  - [country, tax]
                fields:
                  - name: id
                    expression: {sql: cust_id}
                  - name: mail
                    expression: {sql: email}
                  - name: country
                    expression: {sql: country}
                  - name: tax
                    expression: {sql: tax_id}
                  - name: both
                    expression: {sql: country || tax_id}
            """;

    private static Table cust(CatalogConversion c) {
        TableKeys.check(c.schema());
        return Tables.find(c.schema(), "cust").orElseThrow();
    }

    private static Schema schema(Table t) {
        for (String name : List.of("id", "a", "b")) {
            t.addColumn(new Column(name));
        }
        Schema s = new Schema("s");
        s.addTable(t);
        return s;
    }

    private static Index unique(String name, String column) {
        Index i = new Index(name, "btree", List.of(new IndexKey(column, null, null)));
        i.setUnique(true);
        return i;
    }

    private static Table back(OssieModel m) {
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(OssieIO.toYaml(m)));
        TableKeys.check(c.schema());
        return c.schema().getTables().get(0);
    }

    @Test
    void theKeysOfADatasetAreThoseOfItsTable() {
        Table t = cust(OssieToCatalog.convert(OssieIO.read(MODEL)));
        assertEquals(List.of("cust_id"), t.getPrimaryKey());
        assertEquals(List.of(List.of("email"), List.of("country", "tax_id")), t.getUniqueKeys());
        assertNull(t.getIndexes(), "a key is no access path");
    }

    @Test
    void aKeyOverAComputedFieldIsLeftOutWhole() {
        CatalogConversion c =
                OssieToCatalog.convert(
                        OssieIO.read(
                                MODEL.replace("primary_key: [id]", "primary_key: [id, both]")
                                        .replace("- [mail]", "- [mail, both]")));
        Table t = cust(c);
        assertEquals(List.of(), Tables.primaryKey(t));
        assertEquals(List.of(List.of("country", "tax_id")), t.getUniqueKeys());
        assertEquals(2, c.notes().stream().filter(n -> n.contains("key left out")).count());
    }

    @Test
    void statedKeysAndUniqueIndexesComeBackAsTheyWere() {
        Table t = new Table("t");
        Schema s = schema(t);
        t.setPrimaryKey(List.of("id"));
        t.setUniqueKeys(List.of(List.of("a", "b")));
        t.setIndexes(List.of(unique("uq_b", "b")));

        OssieModel m = CatalogToOssie.convert(s, null).model();
        assertEquals(List.of("id"), m.datasets().get(0).primaryKey());
        assertEquals(List.of(List.of("a", "b"), List.of("b")), m.datasets().get(0).uniqueKeys());

        Table back = back(m);
        assertEquals(List.of("id"), back.getPrimaryKey());
        assertEquals(List.of(List.of("a", "b")), back.getUniqueKeys());
        assertEquals("uq_b", back.getIndexes().get(0).getName());
        assertEquals(true, back.getIndexes().get(0).getUnique());
    }

    @Test
    void aKeySaidTwiceIsExportedOnce() {
        Table t = new Table("t");
        Schema s = schema(t);
        t.setUniqueKeys(List.of(List.of("b")));
        t.setIndexes(List.of(unique("uq_b", "b")));
        assertEquals(
                List.of(List.of("b")),
                CatalogToOssie.convert(s, null).model().datasets().get(0).uniqueKeys());
    }

    /** What Ossie says of the keys wins over the extension. */
    @Test
    void anEditedUniqueKeyIsNotUndoneByTheExtension() {
        Table t = new Table("t");
        Schema s = schema(t);
        t.setIndexes(List.of(unique("uq_b", "b")));
        String yaml = OssieIO.toYaml(CatalogToOssie.convert(s, null).model());
        OssieModel m = OssieIO.read(yaml);
        var d = m.datasets().get(0);
        var edited =
                new ai.koryki.ossie.model.Dataset(
                        d.name(),
                        d.source(),
                        d.primaryKey(),
                        List.of(List.of("a")),
                        d.description(),
                        d.aiContext(),
                        d.fields(),
                        d.metrics(),
                        d.nonportableExtensions());
        CatalogConversion c =
                OssieToCatalog.convert(
                        new OssieModel(
                                m.version(),
                                m.name(),
                                m.description(),
                                m.aiContext(),
                                List.of(edited),
                                m.relationships(),
                                m.metrics(),
                                m.nonportableExtensions()));
        Table back = c.schema().getTables().get(0);
        assertEquals(List.of(List.of("a")), Tables.uniqueKeys(back));
        assertEquals("uq_b", back.getIndexes().get(0).getName(), "the access path stays");
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("uq_b")), c.notes().toString());
    }

    /** An edited primary key over a column the extension calls nullable: Ossie's key wins. */
    @Test
    void aPrimaryKeyOfOssieIsNotNullable() {
        Table t = new Table("t");
        Schema s = schema(t);
        t.getColumns().get(0).setNullable(true);
        String yaml = OssieIO.toYaml(CatalogToOssie.convert(s, null).model());
        assertTrue(yaml.contains("  fields:"), yaml);
        String edited = yaml.replaceFirst("( +)fields:", "$1primary_key: [id]\n$1fields:");
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(edited));
        TableKeys.check(c.schema());
        Table back = c.schema().getTables().get(0);
        assertEquals(List.of("id"), back.getPrimaryKey());
        assertNull(back.getColumns().get(0).getNullable());
    }
}
