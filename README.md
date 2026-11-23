# ossie-converter

Converts [Apache Ossie](https://github.com/apache/ossie) semantic models (Layer 1: the model
definition, `core-spec/spec.md`) to and from the koryki catalog (`koryki-core`: `Schema` and `Model`).

Expressions are parsed with the upstream grammar,
[`OssieExpression.g4`](https://github.com/apache/ossie/blob/main/core-spec/grammar/OssieExpression.g4),
copied unchanged into `src/main/antlr/ai/koryki/ossie/expression/`.

## Mapping

| Ossie | koryki catalog |
| :--- | :--- |
| dataset | `Table` (last part of `source`) and `Entity` |
| `source` qualifier shared by all datasets | `Schema.schemaPrefix` |
| field whose expression is one column | `Column` and `Attribute` (`name` = field, `column` = the column) |
| `primary_key` | `Column.pkPos` (1-based, in key order) |
| `unique_keys` | unique `Index` |
| relationship | `Relation` and `Link`; field names are resolved to columns |
| `label`, `description` | the same on `Attribute`, `Entity`, `Table` |
| metric: one aggregate over one dataset | `Measure` of its table (`CatalogConversion.measures()`) |
| `datatype` of a field or metric | `Concept.typeFamily` of the column's (measure's) concept: String `TEXT`, Integer `INTEGER`, Decimal `DECIMAL`, Float `FLOAT`, Boolean `BOOLEAN`, Date `DATE`, Time `TIME`, DateTime `TIMESTAMP`, DateTimeTz `TIMESTAMP` with encoding `INSTANT`. Opaque has no concept; families Ossie has no type for (`BLOB`, `JSON`, ...) read back as Opaque |

Not representable, and reported in `notes()` of the result instead of dropped silently: computed
fields, datasets whose `source` is a query, and datasets in different schemas (the catalog has
one `schemaPrefix`). `dimension` and `ai_context` are not mapped.

### Metrics and measures

A measure is one aggregate expression over the columns of one table, written in KQL. A metric becomes
one if it calls an aggregate (and no window function or `AGG()`), reads only plain fields of a single
dataset (`field` or `source.column` in a dataset-scoped metric, `dataset.field` in a model-scoped one),
and the KQL parser accepts the result. Fields are renamed to their columns and keywords are lower-cased
as KQL has them: `SUM(amount)` over field `amount` of column `o_amount` is `sum(o_amount)`. A metric
across datasets, a window metric or a name that is already a column of the table stays out, with a note.

In the other direction every measure becomes a dataset-scoped metric: columns are renamed to the fields
that expose them, a column no field exposes is written `source.column`.

### Round trip

**catalog → Ossie → catalog is lossless**, tested with the Northwind schema, model and measures through
YAML text. What Ossie has no place for is kept in `nonportable_extensions` under the vendor `KORYKI`, as
the other converters do: labels, comments, concepts, notions, nullability, indexes, members, the
semantic model's links, relations that are conditions and not foreign keys, and measures whose KQL is not
an Ossie expression (those are written as an expression of the dialect `KQL`). A column that no
attribute names becomes a field of its own, marked in the extension, so keys and relations can name it.
Where the converter fills a description from a comment, the extension notes the original; a description
that is changed in Ossie wins over the extension.

**Ossie → catalog → Ossie is not**: `ai_context`, `dimension`, computed fields and
metrics across datasets have no counterpart in the catalog and are dropped, and reported in `notes()`.

## Use

```java
OssieModel ossie = OssieIO.read(Path.of("model.yaml"));       // YAML or JSON
List<Issue> issues = OssieValidator.validate(ossie);          // names, keys, relationships, expressions
CatalogConversion c = OssieToCatalog.convert(ossie);          // c.schema(), c.model(), c.notes()
OssieConversion o = CatalogToOssie.convert(schema, model, measures); // model, measures may be null
OssieIO.write(o.model(), Path.of("out.yaml"));
```

## Build

`koryki-core` comes from `mavenLocal` (it is a SNAPSHOT); publish it first from the `core` repository.

```bash
./gradlew build
```
