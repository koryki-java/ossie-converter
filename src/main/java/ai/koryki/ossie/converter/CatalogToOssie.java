package ai.koryki.ossie.converter;

import ai.koryki.catalog.SchemaToModel;
import ai.koryki.catalog.domain.Attribute;
import ai.koryki.catalog.domain.Entity;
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
import ai.koryki.ossie.model.Expression;
import ai.koryki.ossie.model.Field;
import ai.koryki.ossie.model.NonportableExtension;
import ai.koryki.ossie.model.OssieModel;
import ai.koryki.ossie.model.Relationship;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

        Map<String, Entity> entityOf = new LinkedHashMap<>();
        for (Entity e : semantic.getEntities()) {
            String table = e.getTable() != null ? e.getTable() : e.getName();
            if (entityOf.putIfAbsent(key(table), e) != null) {
                notes.add(
                        e.getName()
                                + ": the table '"
                                + table
                                + "' already has an entity; left out");
            }
        }
        Map<String, Entity> defaults = new LinkedHashMap<>();
        SchemaToModel.convert(schema).getEntities().forEach(e -> defaults.put(key(e.getName()), e));

        List<Dataset> datasets = new ArrayList<>();
        Map<String, Map<String, String>> fieldOfColumn = new LinkedHashMap<>();
        Map<String, String> datasetOfTable = new LinkedHashMap<>();
        for (Table table : schema.getTables()) {
            Entity entity =
                    entityOf.getOrDefault(key(table.getName()), defaults.get(key(table.getName())));
            Map<String, String> fields = new LinkedHashMap<>();
            datasets.add(dataset(schema, table, entity, fields, notes));
            fieldOfColumn.put(key(table.getName()), fields);
            datasetOfTable.put(key(table.getName()), datasets.get(datasets.size() - 1).name());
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
                                        measures.measuresOf(table.getName()),
                                        fieldOfColumn.get(key(table.getName())),
                                        schema,
                                        notes)));
            }
        }

        List<Relationship> relationships = new ArrayList<>();
        for (Relation r : schema.getRelations()) {
            Relationship rel = relationship(r, datasetOfTable, fieldOfColumn, notes);
            if (rel != null) {
                relationships.add(rel);
            }
        }
        String name = first(schema.getName(), semantic.getName(), "model");
        OssieModel ossie =
                new OssieModel(
                        OssieModel.VERSION,
                        name,
                        first(schema.getDescription(), schema.getComment()),
                        null,
                        datasets,
                        relationships,
                        List.of(),
                        List.of());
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
                            null,
                            null,
                            List.of()));
        }
        List<String> primaryKey =
                table.getColumns().stream()
                        .filter(c -> c.getPkPos() > 0)
                        .sorted(Comparator.comparingInt(Column::getPkPos))
                        .map(c -> fieldOfColumn.get(key(c.getName())))
                        .toList();
        if (primaryKey.contains(null)) {
            notes.add(entity.getName() + ": a primary key column has no field; key left out");
            primaryKey = List.of();
        }
        List<List<String>> uniqueKeys = new ArrayList<>();
        if (table.getIndexes() != null) {
            for (Index index : table.getIndexes()) {
                List<String> key = uniqueKey(index, fieldOfColumn);
                if (key != null) {
                    uniqueKeys.add(key);
                }
            }
        }
        String source = OssieExpressions.identifier(table.getName());
        if (schema.getSchemaPrefix() != null && !schema.getSchemaPrefix().isBlank()) {
            source = schema.getSchemaPrefix() + "." + source;
        }
        return new Dataset(
                entity.getName(),
                source,
                primaryKey,
                uniqueKeys,
                first(
                        entity.getDescription(),
                        table.getDescription(),
                        entity.getComment(),
                        table.getComment()),
                null,
                fields,
                List.of(),
                List.of());
    }

    /**
     * The fields of a unique index over plain columns, else null: expression and path keys stay.
     */
    private static List<String> uniqueKey(Index index, Map<String, String> fieldOfColumn) {
        if (!Boolean.TRUE.equals(index.getUnique()) || index.getWhere() != null) {
            return null;
        }
        List<String> key = new ArrayList<>();
        for (IndexKey k : index.getKeys()) {
            String field =
                    k.getPath() == null && k.getColumn() != null
                            ? fieldOfColumn.get(key(k.getColumn()))
                            : null;
            if (field == null) {
                return null;
            }
            key.add(field);
        }
        return key.isEmpty() ? null : key;
    }

    private static Relationship relationship(
            Relation r,
            Map<String, String> datasetOfTable,
            Map<String, Map<String, String>> fieldOfColumn,
            List<String> notes) {
        String from = datasetOfTable.get(key(r.getStartTable()));
        String to = datasetOfTable.get(key(r.getEndTable()));
        List<String> start = fields(r.getStartColumns(), fieldOfColumn.get(key(r.getStartTable())));
        List<String> end = fields(r.getEndColumns(), fieldOfColumn.get(key(r.getEndTable())));
        if (from == null || to == null || start == null || end == null || start.isEmpty()) {
            notes.add(r.getName() + ": an end or a column has no dataset or field; left out");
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
