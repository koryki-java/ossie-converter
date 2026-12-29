package ai.koryki.ossie.converter;

import ai.koryki.catalog.Indexes;
import ai.koryki.catalog.SchemaToModel;
import ai.koryki.catalog.TableNames;
import ai.koryki.catalog.Tables;
import ai.koryki.catalog.domain.Attribute;
import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Index;
import ai.koryki.catalog.schema.IndexKey;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.catalog.schema.Table;
import ai.koryki.catalog.schema.TableIdentifier;
import ai.koryki.measure.Measures;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.Expression;
import ai.koryki.ossie.model.Field;
import ai.koryki.ossie.model.NonportableExtension;
import ai.koryki.ossie.model.OssieModel;
import ai.koryki.ossie.model.Relationship;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * koryki catalog to Ossie (Layer 1); the inverse of {@link OssieToCatalog}.
 *
 * <p>The physical {@link Schema} gives datasets, keys and relationships. The semantic {@link Model}
 * gives the names, labels and descriptions of the fields; without one, the default of {@link
 * SchemaToModel} is used (every column, under its own name). Column types, nullability and concepts
 * are not mapped: Ossie data types are optional and omitted. What a {@link Relation} has beyond
 * columns (condition, symmetry, wording) is kept in a {@code KORYKI} nonportable extension.
 */
public final class CatalogToOssie {

    private CatalogToOssie() {}

    public static OssieConversion convert(Schema schema, Model model) {
        return convert(schema, model, null);
    }

    /**
     * @param model the semantic model of the schema, or {@code null} for the default
     * @param measures the measures of the schema, or {@code null} for none; each becomes a
     *     dataset-scoped metric
     */
    public static OssieConversion convert(Schema schema, Model model, MeasureCatalog measures) {
        Model semantic = model != null ? model : SchemaToModel.convert(schema);
        List<String> notes = new ArrayList<>();

        Map<TableIdentifier, Entity> entityOf = new LinkedHashMap<>();
        for (Entity e : semantic.getEntities()) {
            TableIdentifier table = Tables.identifier(e);
            if (entityOf.putIfAbsent(folded(table), e) != null) {
                notes.add(
                        e.getName()
                                + ": the table '"
                                + Tables.text(table)
                                + "' already has an entity; left out");
            }
        }
        Map<TableIdentifier, Entity> defaults = new LinkedHashMap<>();
        SchemaToModel.convert(schema)
                .getEntities()
                .forEach(e -> defaults.put(folded(Tables.identifier(e)), e));

        List<Dataset> datasets = new ArrayList<>();
        Map<TableIdentifier, Map<String, String>> fieldOfColumn = new LinkedHashMap<>();
        Map<TableIdentifier, String> datasetOfTable = new LinkedHashMap<>();
        for (Table table : schema.getTables()) {
            Entity entity =
                    entityOf.getOrDefault(
                            folded(Tables.identifier(table)),
                            defaults.get(folded(Tables.identifier(table))));
            Map<String, String> fields = new LinkedHashMap<>();
            datasets.add(dataset(schema, table, entity, fields, notes));
            fieldOfColumn.put(folded(Tables.identifier(table)), fields);
            datasetOfTable.put(
                    folded(Tables.identifier(table)), datasets.get(datasets.size() - 1).name());
        }

        if (measures != null) {
            for (int i = 0; i < datasets.size(); i++) {
                Dataset d = datasets.get(i);
                Table table = schema.getTables().get(i);
                datasets.set(
                        i,
                        d.withMetrics(
                                MeasuresToMetrics.convert(
                                        d,
                                        Measures.of(measures, Tables.identifier(table)),
                                        fieldOfColumn.get(folded(Tables.identifier(table))),
                                        schema,
                                        notes)));
            }
        }

        List<Relationship> relationships = new ArrayList<>();
        List<Map<String, Object>> unexported = new ArrayList<>();
        for (Relation r : schema.getRelations()) {
            Relationship rel = relationship(r, datasetOfTable, fieldOfColumn, notes);
            if (rel != null) {
                relationships.add(rel);
            } else {
                // not a foreign key of fields (a condition, say): Ossie has no relationship for
                // it, the extension keeps it
                unexported.add(KorykiStash.map(r));
            }
        }
        String name = first(schema.getName(), semantic.getName(), "model");
        String exported = first(schema.getDescription(), schema.getComment());
        Map<String, Object> stash = new LinkedHashMap<>();
        Map<String, Object> schemaStash = KorykiStash.map(schema, "name", "tables", "relations");
        KorykiStash.describe(schemaStash, schema.getDescription(), exported);
        KorykiStash.put(stash, "schema", schemaStash);
        if (!unexported.isEmpty()) {
            KorykiStash.put(stash, "relations", unexported);
            KorykiStash.put(
                    stash,
                    "relationOrder",
                    schema.getRelations().stream().map(Relation::getName).toList());
        }
        if (model != null) {
            Map<String, Object> modelStash = KorykiStash.map(model, "entities", "links");
            if (name.equals(schema.getName())) {
                modelStash.remove("name");
            }
            KorykiStash.describe(modelStash, model.getDescription(), exported);
            KorykiStash.put(stash, "model", modelStash);
            KorykiStash.put(
                    stash,
                    "links",
                    model.getLinks().stream().map(l -> KorykiStash.map(l)).toList());
        }
        OssieModel ossie =
                new OssieModel(
                        OssieModel.VERSION,
                        name,
                        exported,
                        null,
                        datasets,
                        relationships,
                        List.of(),
                        KorykiStash.write(stash));
        return new OssieConversion(ossie, notes);
    }

    private static Dataset dataset(
            Schema schema,
            Table table,
            Entity entity,
            Map<String, String> fieldOfColumn,
            List<String> notes) {
        Map<String, Column> columns = new LinkedHashMap<>();
        table.getColumns().forEach(c -> columns.put(key(c.getName()), c));
        List<Field> fields = new ArrayList<>();
        for (Attribute a : entity.getAttributes()) {
            String column = a.getColumn() != null ? a.getColumn() : a.getName();
            if (!columns.containsKey(key(column))) {
                notes.add(
                        entity.getName()
                                + "."
                                + a.getName()
                                + ": no column '"
                                + column
                                + "'; left out");
                continue;
            }
            fieldOfColumn.putIfAbsent(key(column), a.getName());
            fields.add(
                    new Field(
                            a.getName(),
                            Expression.of(
                                    OssieExpressions.identifier(
                                            columns.get(key(column)).getName())),
                            null,
                            a.getLabel(),
                            first(a.getDescription(), a.getComment()),
                            TypeMapping.dataType(TypeMapping.of(columns.get(key(column)), schema)),
                            null,
                            List.of()));
        }
        // a column no attribute names is still a column: keys and relations may use it
        List<String> synthetic = new ArrayList<>();
        for (Column c : table.getColumns()) {
            if (fieldOfColumn.containsKey(key(c.getName()))) {
                continue;
            }
            if (fields.stream().anyMatch(f -> f.name().equalsIgnoreCase(c.getName()))) {
                notes.add(
                        entity.getName()
                                + "."
                                + c.getName()
                                + ": the name is taken; column left out");
                continue;
            }
            fieldOfColumn.put(key(c.getName()), c.getName());
            fields.add(
                    new Field(
                            c.getName(),
                            Expression.of(OssieExpressions.identifier(c.getName())),
                            null,
                            null,
                            null,
                            TypeMapping.dataType(TypeMapping.of(c, schema)),
                            null,
                            List.of()));
            synthetic.add(c.getName());
        }
        List<String> primaryKey = fields(Tables.primaryKey(table), fieldOfColumn);
        Map<String, Object> hiddenKeys = new LinkedHashMap<>();
        if (primaryKey == null) {
            notes.add(entity.getName() + ": a primary key column has no field; key left out");
            hiddenKeys.put("primaryKey", Tables.primaryKey(table));
            primaryKey = List.of();
        }
        List<List<String>> uniqueKeys = new ArrayList<>();
        List<List<String>> hidden = new ArrayList<>();
        if (table.getUniqueKeys() != null) {
            for (List<String> columnsOfKey : table.getUniqueKeys()) {
                List<String> key = fields(columnsOfKey, fieldOfColumn);
                if (key == null) {
                    notes.add(
                            entity.getName() + ": a unique key column has no field; key left out");
                    hidden.add(columnsOfKey);
                } else {
                    uniqueKeys.add(key);
                }
            }
        }
        KorykiStash.put(hiddenKeys, "uniqueKeys", hidden);
        if (table.getIndexes() != null) {
            for (Index index : table.getIndexes()) {
                List<String> columnsOfKey = uniqueColumns(index);
                List<String> key =
                        columnsOfKey == null ? null : fields(columnsOfKey, fieldOfColumn);
                // a key the table states too is one key
                if (key != null && uniqueKeys.stream().noneMatch(k -> sameNames(k, key))) {
                    uniqueKeys.add(key);
                }
            }
        }
        // each part is one name and is quoted as it needs
        List<String> sourceParts = new ArrayList<>(TableNames.qualifier(schema, table));
        sourceParts.add(table.getName());
        String source =
                sourceParts.stream()
                        .map(OssieExpressions::identifier)
                        .collect(Collectors.joining("."));
        String exported =
                first(
                        entity.getDescription(),
                        table.getDescription(),
                        entity.getComment(),
                        table.getComment());
        return new Dataset(
                entity.getName(),
                source,
                primaryKey,
                uniqueKeys,
                exported,
                null,
                fields,
                List.of(),
                KorykiStash.write(stash(table, entity, synthetic, exported, hiddenKeys)));
    }

    /** What Ossie has no place for in a table, its entity and their columns and attributes. */
    private static Map<String, Object> stash(
            Table table,
            Entity entity,
            List<String> synthetic,
            String exported,
            Map<String, Object> hiddenKeys) {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> t =
                KorykiStash.map(table, "name", "columns", "primaryKey", "uniqueKeys");
        // the keys are Ossie's to say; here are only those it cannot, for want of a field
        t.putAll(hiddenKeys);
        KorykiStash.describe(t, table.getDescription(), exported);
        List<String> exposed = new ArrayList<>();
        for (Attribute a : entity.getAttributes()) {
            String c = a.getColumn() != null ? a.getColumn() : a.getName();
            if (exposed.stream().noneMatch(x -> x.equalsIgnoreCase(c))) {
                exposed.add(c);
            }
        }
        List<String> names = table.getColumns().stream().map(Column::getName).toList();
        if (!names.equals(exposed)) {
            t.put("columnOrder", names);
        }
        KorykiStash.put(data, "table", t);
        Map<String, Object> e = KorykiStash.map(entity, "name", "attributes");
        KorykiStash.describe(e, entity.getDescription(), exported);
        KorykiStash.put(data, "entity", e);
        List<Map<String, Object>> columns = new ArrayList<>();
        for (Column c : table.getColumns()) {
            Map<String, Object> m = KorykiStash.map(c);
            boolean unexposed = exposed.stream().noneMatch(x -> x.equalsIgnoreCase(c.getName()));
            if (unexposed
                    || m.keySet().stream().anyMatch(k -> !k.equals("name") && !k.equals("pkPos"))) {
                columns.add(m);
            }
        }
        KorykiStash.put(data, "columns", columns);
        List<Map<String, Object>> attributes = new ArrayList<>();
        for (Attribute a : entity.getAttributes()) {
            Map<String, Object> m = KorykiStash.map(a, "label", "column");
            KorykiStash.describe(m, a.getDescription(), first(a.getDescription(), a.getComment()));
            if (m.keySet().stream().anyMatch(k -> !k.equals("name"))) {
                attributes.add(m);
            }
        }
        KorykiStash.put(data, "attributes", attributes);
        KorykiStash.put(data, "syntheticFields", synthetic);
        return data;
    }

    /** The columns of a unique index over all rows and plain columns, else null. */
    static List<String> uniqueColumns(Index index) {
        if (!Boolean.TRUE.equals(index.getUnique())
                || !Indexes.coversAllRows(index)
                || index.getKeys().isEmpty()
                || index.getKeys().stream()
                        .anyMatch(k -> k.getColumn() == null || Indexes.hasPath(k))) {
            return null;
        }
        return index.getKeys().stream().map(IndexKey::getColumn).toList();
    }

    /** Whether two keys name the same columns or fields, in any order and case. */
    static boolean sameNames(List<String> a, List<String> b) {
        return a.stream()
                .map(CatalogToOssie::key)
                .collect(Collectors.toSet())
                .equals(b.stream().map(CatalogToOssie::key).collect(Collectors.toSet()));
    }

    private static Relationship relationship(
            Relation r,
            Map<TableIdentifier, String> datasetOfTable,
            Map<TableIdentifier, Map<String, String>> fieldOfColumn,
            List<String> notes) {
        TableIdentifier startTable = folded(Tables.startIdentifier(r));
        TableIdentifier endTable = folded(Tables.endIdentifier(r));
        String from = datasetOfTable.get(startTable);
        String to = datasetOfTable.get(endTable);
        List<String> start = fields(r.getStartColumns(), fieldOfColumn.get(startTable));
        List<String> end = fields(r.getEndColumns(), fieldOfColumn.get(endTable));
        if (from == null || to == null || start == null || end == null || start.isEmpty()) {
            notes.add(
                    r.getName()
                            + ": not a relationship of fields; kept in the KORYKI extension only");
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (r.getCondition() != null) {
            data.put("condition", r.getCondition());
        }
        if (r.isSymmetric()) {
            data.put("symmetric", true);
        }
        if (r.getComment() != null) {
            data.put("comment", r.getComment());
        }
        if (r.getDescription() != null) {
            data.put("description", r.getDescription());
        }
        List<NonportableExtension> extensions =
                data.isEmpty()
                        ? List.of()
                        : List.of(new NonportableExtension(OssieToCatalog.VENDOR, data));
        return new Relationship(r.getName(), from, to, start, end, null, extensions);
    }

    /** A table as the converter compares tables: names and qualifier parts without case. */
    private static TableIdentifier folded(TableIdentifier id) {
        return new TableIdentifier(
                id.qualifier().stream().map(CatalogToOssie::key).toList(), key(id.name()));
    }

    private static List<String> fields(List<String> columns, Map<String, String> fieldOfColumn) {
        if (fieldOfColumn == null) {
            return null;
        }
        List<String> fields = new ArrayList<>();
        for (String c : columns) {
            String f = fieldOfColumn.get(key(c));
            if (f == null) {
                return null;
            }
            fields.add(f);
        }
        return fields;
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
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }
}
