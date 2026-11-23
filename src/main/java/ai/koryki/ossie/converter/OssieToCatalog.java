package ai.koryki.ossie.converter;

import ai.koryki.catalog.domain.Attribute;
import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.domain.Link;
import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Index;
import ai.koryki.catalog.schema.IndexKey;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.catalog.schema.Table;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.Field;
import ai.koryki.ossie.model.NonportableExtension;
import ai.koryki.ossie.model.OssieModel;
import ai.koryki.ossie.model.Relationship;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Ossie (Layer 1) to koryki catalog.
 *
 * <ul>
 *   <li>dataset: {@link Table} (the last part of {@code source}) and {@link Entity}
 *   <li>field whose expression is one column: {@link Column} and {@link Attribute}; the field name
 *       is the attribute name, the column the attribute's {@code column}
 *   <li>{@code primary_key}: {@code pkPos} of the columns; {@code unique_keys}: unique {@link
 *       Index}
 *   <li>relationship: {@link Relation} and {@link Link}, with the field names resolved to columns
 *   <li>the qualifier of {@code source} that all datasets share: {@code schemaPrefix}
 *   <li>metric: a measure of its table, see {@link MetricsToMeasures}
 * </ul>
 *
 * Computed fields, data types, dimension flags, AI context and datasets that are queries have no
 * counterpart in the catalog; each is reported in the {@link CatalogConversion#notes()}.
 */
public final class OssieToCatalog {

    /** Vendor name under which {@link CatalogToOssie} keeps what a relationship cannot express. */
    public static final String VENDOR = "KORYKI";

    private OssieToCatalog() {}

    public static CatalogConversion convert(OssieModel ossie) {
        List<Issue> issues = OssieValidator.validate(ossie);
        if (OssieValidator.hasErrors(issues)) {
            throw new IllegalArgumentException(
                    "invalid Ossie model: "
                            + String.join(
                                    "; ",
                                    issues.stream()
                                            .filter(i -> i.severity() == Issue.Severity.ERROR)
                                            .map(Issue::toString)
                                            .toList()));
        }
        List<String> notes = new ArrayList<>();
        Schema schema = new Schema(ossie.name());
        schema.setDescription(ossie.description());
        Model model = new Model(ossie.name());
        model.setDescription(ossie.description());

        Map<String, Built> built = new LinkedHashMap<>();
        Set<String> prefixes = new LinkedHashSet<>();
        for (Dataset d : ossie.datasets()) {
            if (isQuery(d.source())) {
                notes.add(d.name() + ": the source is a query, not a table; dataset skipped");
                continue;
            }
            List<String> parts = OssieExpressions.splitName(d.source());
            prefixes.add(String.join(".", parts.subList(0, parts.size() - 1)));
            Built b = dataset(d, parts.get(parts.size() - 1), notes);
            built.put(key(d.name()), b);
            schema.addTable(b.table);
            model.getEntities().add(b.entity);
        }
        if (prefixes.size() == 1 && !prefixes.iterator().next().isEmpty()) {
            schema.setSchemaPrefix(prefixes.iterator().next());
        } else if (prefixes.size() > 1) {
            notes.add("the sources have different qualifiers " + prefixes + "; none is kept");
        }
        for (Relationship r : ossie.relationships()) {
            relationship(r, built, schema, model, notes);
        }
        MeasureCatalog measures = MetricsToMeasures.convert(ossie, built, notes);
        return new CatalogConversion(schema, model, measures, notes);
    }

    record Built(Table table, Entity entity, Map<String, String> columnOfField) {}

    private static Built dataset(Dataset d, String tableName, List<String> notes) {
        Table table = new Table(tableName);
        table.setDescription(d.description());
        Entity entity = new Entity(d.name());
        entity.setTable(tableName);
        entity.setDescription(d.description());
        Map<String, Column> columns = new LinkedHashMap<>();
        Map<String, String> columnOfField = new LinkedHashMap<>();
        for (Field f : d.fields()) {
            Optional<String> column =
                    f.expression().portable().flatMap(OssieExpressions::columnName);
            if (column.isEmpty()) {
                notes.add(d.name() + "." + f.name() + ": a computed field has no column; left out");
                continue;
            }
            String c = column.get();
            columnOfField.put(key(f.name()), c);
            columns.computeIfAbsent(
                    key(c),
                    k -> {
                        Column col = new Column(c);
                        table.addColumn(col);
                        return col;
                    });
            Attribute a = new Attribute(f.name());
            a.setLabel(f.label());
            a.setDescription(f.description());
            if (!f.name().equals(c)) {
                a.setColumn(c);
            }
            entity.addColumn(a);
        }
        int pos = 1;
        for (String name : d.primaryKey()) {
            Column c = column(columns, columnOfField, name);
            if (c == null) {
                notes.add(d.name() + ".primary_key: '" + name + "' is not a column; left out");
            } else {
                c.setPkPos(pos++);
            }
        }
        List<Index> indexes = new ArrayList<>();
        for (List<String> uk : d.uniqueKeys()) {
            List<IndexKey> keys = new ArrayList<>();
            for (String name : uk) {
                Column c = column(columns, columnOfField, name);
                if (c != null) {
                    keys.add(new IndexKey(c.getName(), null, null));
                }
            }
            if (keys.size() == uk.size()) {
                Index index = new Index(tableName + "_uk" + (indexes.size() + 1), null, keys);
                index.setUnique(true);
                indexes.add(index);
            } else {
                notes.add(d.name() + ".unique_keys " + uk + ": names a computed field; left out");
            }
        }
        if (!indexes.isEmpty()) {
            table.setIndexes(indexes);
        }
        return new Built(table, entity, columnOfField);
    }

    private static void relationship(
            Relationship r,
            Map<String, Built> built,
            Schema schema,
            Model model,
            List<String> notes) {
        Built from = built.get(key(r.from()));
        Built to = built.get(key(r.to()));
        if (from == null || to == null) {
            notes.add(r.name() + ": an end is a dataset that was left out; relationship skipped");
            return;
        }
        List<String> start = columns(r.fromColumns(), from);
        List<String> end = columns(r.toColumns(), to);
        if (start == null || end == null) {
            notes.add(r.name() + ": names a computed field; relationship skipped");
            return;
        }
        Relation relation = new Relation(r.name());
        relation.setStartTable(from.table.getName());
        relation.setEndTable(to.table.getName());
        relation.setStartColumns(start);
        relation.setEndColumns(end);
        Link link = new Link();
        link.setName(r.name());
        link.setRelations(new ArrayList<>(List.of(r.name())));
        for (NonportableExtension e : r.nonportableExtensions()) {
            if (VENDOR.equalsIgnoreCase(e.vendorName())) {
                relation.setCondition(text(e.data().get("condition")));
                relation.setSymmetric(Boolean.TRUE.equals(e.data().get("symmetric")));
                relation.setComment(text(e.data().get("comment")));
                relation.setDescription(text(e.data().get("description")));
                link.setComment(relation.getComment());
                link.setDescription(relation.getDescription());
            }
        }
        schema.addRelation(relation);
        model.getLinks().add(link);
    }

    private static List<String> columns(List<String> fields, Built b) {
        List<String> columns = new ArrayList<>();
        for (String f : fields) {
            String c = b.columnOfField.get(key(f));
            if (c == null) {
                return null;
            }
            columns.add(c);
        }
        return columns;
    }

    private static Column column(
            Map<String, Column> columns, Map<String, String> columnOfField, String field) {
        String c = columnOfField.get(key(field));
        return c == null ? null : columns.get(key(c));
    }

    /** A source that is not a (qualified) table name: whitespace or parentheses outside quotes. */
    private static boolean isQuery(String source) {
        String bare = source.replaceAll("\"([^\"]|\"\")*\"", "");
        return bare.isBlank() || bare.matches("(?s).*[\\s()].*");
    }

    private static String text(Object o) {
        return o == null ? null : o.toString();
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
