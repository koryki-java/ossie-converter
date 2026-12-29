package ai.koryki.ossie.converter;

import ai.koryki.catalog.Tables;
import ai.koryki.catalog.domain.Attribute;
import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.domain.Link;
import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Column;
import ai.koryki.catalog.schema.Concept;
import ai.koryki.catalog.schema.Index;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.catalog.schema.Table;
import ai.koryki.catalog.schema.TableIdentifier;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.DataType;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.Field;
import ai.koryki.ossie.model.NonportableExtension;
import ai.koryki.ossie.model.OssieModel;
import ai.koryki.ossie.model.Relationship;
import java.util.ArrayList;
import java.util.Comparator;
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
 *   <li>field whose expression is one column: {@link Column} and {@link Attribute}; the attribute
 *       name is the field name in KQL's form, the column the attribute's {@code column}
 *   <li>names: KQL has lower-case names only, so a name is lower-cased and made of {@code
 *       [a-z0-9_]}. The stored spelling of a table or column follows SQL: written without quotes it
 *       is lower case (every engine reaches its own spelling with it), written in quotes it is
 *       kept, and the renderer quotes it again
 *   <li>{@code primary_key}: {@link Table#getPrimaryKey}, and {@code pkPos} of the columns; {@code
 *       unique_keys}: {@link Table#getUniqueKeys}, or the unique {@link Index} the extension has
 *   <li>relationship: {@link Relation} and {@link Link}, with the field names resolved to columns
 *   <li>the schema of {@code source}: {@code schemaPrefix}, one name, if all datasets share it;
 *       else the {@link Table#getQualifier qualifier} of each table. A database in front of it is
 *       not kept: the connection is to one
 *   <li>two datasets over one table: the catalog has one table of a name, so the second is skipped,
 *       with a note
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
        // the schemas of all the sources: one in common is the schema's prefix, else each table
        // says where it is
        Set<String> prefixes = new LinkedHashSet<>();
        for (Dataset d : ossie.datasets()) {
            if (!isQuery(d.source())) {
                List<OssieExpressions.Name> parts = OssieExpressions.splitParts(d.source());
                prefixes.add(parts.size() > 1 ? stored(parts.get(parts.size() - 2)) : "");
            }
        }
        boolean perTable = prefixes.size() > 1;
        Set<TableIdentifier> identities = new java.util.HashSet<>();
        Set<String> entityNames = new java.util.HashSet<>();
        for (Dataset d : ossie.datasets()) {
            if (isQuery(d.source())) {
                notes.add(d.name() + ": the source is a query, not a table; dataset skipped");
                continue;
            }
            List<OssieExpressions.Name> parts = OssieExpressions.splitParts(d.source());
            String tableName = stored(parts.get(parts.size() - 1));
            // a database in front of the schema is the connection's
            String schemaName = parts.size() > 1 ? stored(parts.get(parts.size() - 2)) : "";
            List<String> qualifier =
                    !perTable ? null : schemaName.isEmpty() ? List.of() : List.of(schemaName);
            Table probe = new Table(tableName);
            probe.setQualifier(qualifier);
            if (!identities.add(Tables.identifier(probe))) {
                notes.add(
                        d.name()
                                + ": the table '"
                                + Tables.text(Tables.identifier(probe))
                                + "' is a dataset already; dataset skipped");
                continue;
            }
            if (parts.size() > 2) {
                String database =
                        parts.subList(0, parts.size() - 2).stream()
                                .map(OssieExpressions.Name::text)
                                .collect(java.util.stream.Collectors.joining("."));
                String note =
                        "the source qualifier '"
                                + database
                                + "' is not kept; the connection says which database";
                if (!notes.contains(note)) {
                    notes.add(note);
                }
            }
            String entityName = unique(kqlName(d.name()), entityNames);
            if (!entityName.equals(d.name())) {
                notes.add(d.name() + ": is called '" + entityName + "' in KQL");
            }
            Built b = dataset(d, tableName, entityName, notes);
            b.table.setQualifier(qualifier);
            // the entity names its table with the table's own qualifier
            b.entity.setTableQualifier(qualifier == null || qualifier.isEmpty() ? null : qualifier);
            built.put(key(d.name()), b);
            schema.addTable(b.table);
            model.getEntities().add(b.entity);
        }
        if (!perTable && !prefixes.isEmpty() && !prefixes.iterator().next().isEmpty()) {
            schema.setSchemaPrefix(prefixes.iterator().next());
        }
        Set<String> linkNames = new java.util.HashSet<>();
        for (Relationship r : ossie.relationships()) {
            relationship(r, built, schema, model, notes, linkNames);
        }
        restore(ossie, schema, model);
        MeasureCatalog measures = MetricsToMeasures.convert(ossie, built, notes);
        // after the measures: they add the columns they read, and those need a concept too
        defaults(schema, notes);
        return new CatalogConversion(schema, model, measures, notes);
    }

    /**
     * What a catalog needs of every column and Ossie does not say: a concept, and a physical type
     * for it. A field without a {@code datatype} is TEXT, the one family every value has; a family
     * without a physical type gets the standard's name for it. Each default is a note.
     */
    private static void defaults(Schema schema, List<String> notes) {
        for (Table table : schema.getTables()) {
            List<String> untyped = new ArrayList<>();
            for (Column c : table.getColumns()) {
                if (c.getConcept() == null && c.getConceptRef() == null) {
                    Concept text = new Concept();
                    text.setTypeFamily("TEXT");
                    c.setConcept(text);
                    untyped.add(c.getName());
                }
            }
            if (!untyped.isEmpty()) {
                notes.add(
                        table.getName()
                                + ": no datatype for "
                                + untyped
                                + "; the columns are taken as TEXT");
            }
        }
        List<Concept> concepts = new ArrayList<>();
        schema.getTables()
                .forEach(
                        t ->
                                t.getColumns()
                                        .forEach(
                                                c -> {
                                                    if (c.getConcept() != null) {
                                                        concepts.add(c.getConcept());
                                                    }
                                                }));
        if (schema.getConcepts() != null) {
            concepts.addAll(schema.getConcepts().values());
        }
        for (Concept concept : concepts) {
            if (concept.getDialectType() == null && concept.getTypeFamily() != null) {
                concept.setDialectType(TypeMapping.physical(concept.getTypeFamily()));
            }
        }
    }

    record Built(Table table, Entity entity, Map<String, String> columnOfField) {}

    private static Built dataset(
            Dataset d, String tableName, String entityName, List<String> notes) {
        Table table = new Table(tableName);
        table.setDescription(d.description());
        Entity entity = new Entity(entityName);
        entity.setTable(tableName);
        entity.setDescription(d.description());
        Map<String, Column> columns = new LinkedHashMap<>();
        Map<String, String> columnOfField = new LinkedHashMap<>();
        Map<String, DataType> types = new LinkedHashMap<>();
        Set<String> attributeNames = new java.util.HashSet<>();
        for (Field f : d.fields()) {
            Optional<String> column =
                    f.expression()
                            .convertible()
                            .flatMap(OssieExpressions::columnRef)
                            .map(OssieToCatalog::stored);
            if (column.isPresent() && f.expression().portable().isEmpty()) {
                notes.add(d.name() + "." + f.name() + ": read from its ANSI_SQL expression");
            }
            if (column.isEmpty()) {
                notes.add(d.name() + "." + f.name() + ": a computed field has no column; left out");
                continue;
            }
            String c = column.get();
            columnOfField.put(key(f.name()), c);
            if (f.datatype() != null) {
                DataType earlier = types.putIfAbsent(c, f.datatype());
                if (earlier != null && earlier != f.datatype()) {
                    notes.add(
                            d.name()
                                    + "."
                                    + f.name()
                                    + ": the column '"
                                    + c
                                    + "' is "
                                    + earlier
                                    + " already; "
                                    + f.datatype()
                                    + " left out");
                }
            }
            columns.computeIfAbsent(
                    c,
                    k -> {
                        Column col = new Column(c);
                        table.addColumn(col);
                        return col;
                    });
            String attribute = unique(kqlName(f.name()), attributeNames);
            if (!attribute.equals(f.name())) {
                notes.add(d.name() + "." + f.name() + ": is called '" + attribute + "' in KQL");
            }
            Attribute a = new Attribute(attribute);
            a.setLabel(f.label());
            a.setDescription(f.description());
            if (!attribute.equals(c)) {
                a.setColumn(c);
            }
            entity.addColumn(a);
        }
        restore(d, table, entity);
        keys(d, table, columnOfField, notes);
        types.forEach((column, type) -> setType(columns.get(column), type));
        return new Built(table, entity, columnOfField);
    }

    /**
     * The keys, which Ossie says: what the extension has besides is only what Ossie could not. A
     * key that names a field without a column is left out whole, for a part of a key is none.
     */
    private static void keys(
            Dataset d, Table table, Map<String, String> columnOfField, List<String> notes) {
        // of the extension, where it is restored
        List<String> hiddenPrimary = table.getPrimaryKey();
        List<List<String>> unique = new ArrayList<>();
        int i = 0;
        for (List<String> uk : d.uniqueKeys()) {
            List<String> key =
                    columnsOfKey(d.name() + ".unique_keys[" + i++ + "]", uk, columnOfField, notes);
            if (key != null) {
                unique.add(key);
            }
        }
        List<List<String>> said = List.copyOf(unique);
        if (table.getIndexes() != null) {
            for (Index index : table.getIndexes()) {
                List<String> columns = CatalogToOssie.uniqueColumns(index);
                if (columns == null || !columnOfField.values().containsAll(columns)) {
                    continue;
                }
                if (said.stream().anyMatch(k -> CatalogToOssie.sameNames(k, columns))) {
                    // the index says it, as before
                    unique.removeIf(k -> CatalogToOssie.sameNames(k, columns));
                } else {
                    index.setUnique(null);
                    notes.add(
                            d.name()
                                    + ": the index '"
                                    + index.getName()
                                    + "' is no unique one any more, unique_keys does not have "
                                    + columns);
                }
            }
        }
        if (table.getUniqueKeys() != null) {
            unique.addAll(table.getUniqueKeys());
        }
        table.setUniqueKeys(unique.isEmpty() ? null : unique);

        List<String> primary =
                d.primaryKey().isEmpty()
                        ? hiddenPrimary
                        : columnsOfKey(
                                d.name() + ".primary_key", d.primaryKey(), columnOfField, notes);
        List<String> key = primary == null ? List.of() : primary;
        // the positions as well, for a reader that still asks the columns
        table.getColumns().forEach(c -> c.setPkPos(key.indexOf(c.getName()) + 1));
        boolean nullable =
                table.getColumns().stream()
                        .anyMatch(
                                c ->
                                        key.contains(c.getName())
                                                && Boolean.TRUE.equals(c.getNullable()));
        // the catalog refuses a primaryKey over a nullable column, and takes the older form
        table.setPrimaryKey(key.isEmpty() || nullable ? null : key);
    }

    private static List<String> columnsOfKey(
            String path,
            List<String> fields,
            Map<String, String> columnOfField,
            List<String> notes) {
        List<String> columns = new ArrayList<>();
        for (String f : fields) {
            String c = columnOfField.get(key(f));
            if (c == null || columns.contains(c)) {
                notes.add(
                        path
                                + " "
                                + fields
                                + ": '"
                                + f
                                + (c == null
                                        ? "' is no column (computed or unknown); key left out"
                                        : "' is a column the key has already; key left out"));
                return null;
            }
            columns.add(c);
        }
        return columns;
    }

    /**
     * The type of the column as the field says it. A concept the column has already, from the
     * extension, stays if it says the same; if not, its type is changed and the rest kept.
     */
    private static void setType(Column column, DataType type) {
        if (type == DataType.OPAQUE || column.getConceptRef() != null) {
            return;
        }
        Concept existing = column.getConcept();
        if (existing != null && TypeMapping.dataType(existing) == type) {
            return;
        }
        Concept derived = TypeMapping.concept(type);
        if (existing == null) {
            column.setConcept(derived);
        } else {
            existing.setTypeFamily(derived.getTypeFamily());
            existing.setTypeEncoding(derived.getTypeEncoding());
            // the physical type of the old one no longer fits
            existing.setDialectType(null);
        }
    }

    /** Puts back what {@link CatalogToOssie} kept of the table and its entity. */
    private static void restore(Dataset d, Table table, Entity entity) {
        Map<String, Object> stash = KorykiStash.read(d.nonportableExtensions());
        if (stash.isEmpty()) {
            return;
        }
        Map<String, Object> t = KorykiStash.sub(stash, "table");
        Table st = KorykiStash.bean(t, Table.class);
        table.setLabel(st.getLabel());
        table.setComment(st.getComment());
        table.setDescription(KorykiStash.restoreDescription(t, d.description()));
        if (st.getIndexes() != null && !st.getIndexes().isEmpty()) {
            table.setIndexes(st.getIndexes());
        }
        table.setPrimaryKey(st.getPrimaryKey());
        table.setUniqueKeys(st.getUniqueKeys());
        Map<String, Object> e = KorykiStash.sub(stash, "entity");
        Entity se = KorykiStash.bean(e, Entity.class);
        entity.setLabel(se.getLabel());
        entity.setComment(se.getComment());
        entity.setTable(se.getTable());
        entity.setDescription(KorykiStash.restoreDescription(e, d.description()));

        Map<String, Column> columns = new LinkedHashMap<>();
        table.getColumns().forEach(c -> columns.put(key(c.getName()), c));
        for (Column sc : KorykiStash.beans(KorykiStash.list(stash, "columns"), Column.class)) {
            Column c = columns.get(key(sc.getName()));
            if (c == null) {
                // a column that no field exposes
                table.addColumn(sc);
            } else {
                c.setNullable(sc.getNullable());
                c.setNamePos(sc.getNamePos());
                c.setConceptRef(sc.getConceptRef());
                c.setConcept(sc.getConcept());
            }
        }
        if (t.get("columnOrder") instanceof List<?> order) {
            List<String> names = order.stream().map(String::valueOf).toList();
            List<Column> sorted = new ArrayList<>(table.getColumns());
            sorted.sort(
                    Comparator.comparingInt(
                            c -> {
                                int i = names.indexOf(c.getName());
                                return i < 0 ? Integer.MAX_VALUE : i;
                            }));
            table.setColumns(sorted);
        }
        if (stash.get("syntheticFields") instanceof List<?> synthetic) {
            entity.setAttributes(
                    entity.getAttributes().stream()
                            .filter(a -> !synthetic.contains(a.getName()))
                            .toList());
        }
        for (Map<String, Object> sa : KorykiStash.list(stash, "attributes")) {
            Attribute stashed = KorykiStash.bean(sa, Attribute.class);
            entity.getAttribute(stashed.getName())
                    .ifPresent(
                            a -> {
                                a.setComment(stashed.getComment());
                                a.setMembers(stashed.getMembers());
                                a.setDescription(
                                        KorykiStash.restoreDescription(sa, a.getDescription()));
                            });
        }
    }

    /** Puts back what {@link CatalogToOssie} kept of the schema and the semantic model. */
    private static void restore(OssieModel ossie, Schema schema, Model model) {
        Map<String, Object> stash = KorykiStash.read(ossie.nonportableExtensions());
        if (stash.isEmpty()) {
            return;
        }
        Map<String, Object> s = KorykiStash.sub(stash, "schema");
        Schema ss = KorykiStash.bean(s, Schema.class);
        schema.setLabel(ss.getLabel());
        schema.setComment(ss.getComment());
        schema.setConcepts(ss.getConcepts());
        schema.setDescription(KorykiStash.restoreDescription(s, ossie.description()));
        if (schema.getSchemaPrefix() == null) {
            schema.setSchemaPrefix(ss.getSchemaPrefix());
        }
        for (Relation r : KorykiStash.beans(KorykiStash.list(stash, "relations"), Relation.class)) {
            schema.addRelation(r);
        }
        if (stash.get("relationOrder") instanceof List<?> order) {
            List<String> names = order.stream().map(String::valueOf).toList();
            List<Relation> sorted = new ArrayList<>(schema.getRelations());
            sorted.sort(
                    Comparator.comparingInt(
                            r -> {
                                int i = names.indexOf(r.getName());
                                return i < 0 ? Integer.MAX_VALUE : i;
                            }));
            schema.setRelations(sorted);
        }
        Map<String, Object> m = KorykiStash.sub(stash, "model");
        if (!m.isEmpty()) {
            Model sm = KorykiStash.bean(m, Model.class);
            model.setLabel(sm.getLabel());
            model.setComment(sm.getComment());
            model.setNotions(sm.getNotions());
            model.setDescription(KorykiStash.restoreDescription(m, ossie.description()));
            if (sm.getName() != null && ossie.name().equals(schema.getName())) {
                model.setName(sm.getName());
            }
        }
        List<Link> links = KorykiStash.beans(KorykiStash.list(stash, "links"), Link.class);
        if (!links.isEmpty()) {
            model.setLinks(links);
        }
    }

    private static void relationship(
            Relationship r,
            Map<String, Built> built,
            Schema schema,
            Model model,
            List<String> notes,
            Set<String> linkNames) {
        Built from = built.get(key(r.from()));
        Built to = built.get(key(r.to()));
        if (from == null || to == null) {
            notes.add(r.name() + ": an end is a dataset that was left out; relationship skipped");
            return;
        }
        List<String> start = columns(r.fromColumns(), from);
        List<String> end = columns(r.toColumns(), to);
        if (start == null || end == null) {
            notes.add(
                    r.name()
                            + ": names a field that is no column (computed or unknown); relationship skipped");
            return;
        }
        Relation relation = new Relation(r.name());
        relation.setStartTable(from.table.getName());
        relation.setStartQualifier(from.table.getQualifier());
        relation.setEndTable(to.table.getName());
        relation.setEndQualifier(to.table.getQualifier());
        relation.setStartColumns(start);
        relation.setEndColumns(end);
        Link link = new Link();
        link.setName(unique(kqlName(r.name()), linkNames));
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

    /** A source that is not a (qualified) table name: whitespace or parentheses outside quotes. */
    private static boolean isQuery(String source) {
        String bare = source.replaceAll("\"([^\"]|\"\")*\"", "");
        return source.isBlank() || bare.matches("(?s).*[\\s()].*");
    }

    private static String text(Object o) {
        return o == null ? null : o.toString();
    }

    /**
     * The spelling the database stores. SQL folds a name written without quotes, and every engine
     * either folds it to the same case it matches or ignores case, so the lower-case form reaches
     * it on all of them. A quoted name is matched literally and keeps its case.
     */
    private static String stored(OssieExpressions.Name name) {
        return name.quoted() ? name.text() : name.text().toLowerCase(Locale.ROOT);
    }

    /**
     * The name in KQL, which has no quoted names: lower case, with every character outside {@code
     * [a-z0-9_]} an underscore, and an underscore in front of a leading digit.
     */
    static String kqlName(String name) {
        String n = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        return n.isEmpty() || Character.isDigit(n.charAt(0)) ? "_" + n : n;
    }

    /** The name, or the name with a number if {@code taken} has it: two names can fold to one. */
    private static String unique(String name, Set<String> taken) {
        String n = name;
        for (int i = 2; !taken.add(n); i++) {
            n = name + "_" + i;
        }
        return n;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
