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
| `primary_key` | `Table.primaryKey`, and `Column.pkPos` for older readers |
| `unique_keys` | `Table.uniqueKeys`; a unique `Index` over plain columns is exported as one too |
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

The tables a measure joins (`joins`: alias, entity, link) have no place in an Ossie metric, whose expression reads the
fields of its dataset. They travel in the `KORYKI` extension of the metric with the rest of the measure, and come back
with it, so a measure that joins a table (`p.category_id` of a `products` join) survives the round trip. Another
Ossie tool sees the expression and not the join.

### Expressions: Ossie's functions in KQL

`koryki-core` has no aliases, so a function that Ossie names differently is translated here
(`OssieToKql`, used for every metric that becomes a measure). What KQL cannot say is not guessed: the
metric stays out and `notes()` says why.

| Ossie | KQL |
| :--- | :--- |
| `STDDEV`, `VARIANCE` | `stddev_samp`, `var_samp` |
| `COUNT(DISTINCT x)`, `COUNT(*)` | `count_distinct(x)`, `count()` |
| `PERCENTILE_CONT(p) WITHIN GROUP (ORDER BY x)`, `PERCENTILE_DISC` | `quantile_cont(p, x)`, `quantile_disc(p, x)` |
| `SUM(x) FILTER (WHERE p)`, `COUNT(*) FILTER (WHERE p)` | `sum(case(p, x))`, `count(case(p, 1))` |
| `CASE WHEN … END`, simple `CASE x WHEN …`, `IF`, `IFF` | `case(…)` |
| `IFNULL`, `NVL`, `NVL2`, `ZEROIFNULL`, `NULLIFZERO` | `coalesce`, `case(NOT a ISNULL, …)`, `coalesce(x, 0)`, `nullif(x, 0)` |
| `LENGTH`, `STARTSWITH`, `ENDSWITH`, `CEILING`, `TRUNCATE`, `REGEXP_EXTRACT`, `CHARINDEX`, `POSITION(a IN b)` | `char_length`, `starts_with`, `ends_with`, `ceil`, `trunc`, `regexp_substr`, `position(a, b)` |
| `a \|\| b`, `a % b` | `concat(a, b)`, `mod(a, b)` |
| `ILIKE`, `NOT LIKE`, `NOT IN`, `NOT BETWEEN` | `lower(a) LIKE lower(b)`, `NOT a LIKE b`, `NOT a IN (…)`, `NOT a BETWEEN …` |
| `IS NULL`, `IS [NOT] DISTINCT FROM` | `a ISNULL`, `a DISTINCT b` (`NOT` in front for the negation) |
| `CURRENT_DATE`, `CURRENT_TIMESTAMP` | `today()`, `now()` |
| `EXTRACT(part FROM x)`, `DATE_PART('part', x)` | `year(x)`, `month(x)` … |
| `DATEADD(day\|week\|month\|quarter\|year, n, x)` | `day_add`, `day_add(x, n * 7)`, `month_add`, `month_add(x, n * 3)`, `year_add` |
| `DATEDIFF(day\|month\|year, a, b)` | `days_between`, `months_between`, `years_between` |
| `CAST(x AS INT\|BIGINT\|DOUBLE\|VARCHAR\|DATE\|…)`, `DATE '…'` | `to_integer(x)`, `to_bigint`, `to_double`, `to_text`, `to_date`, … |
| `TRY_CAST(x AS INT\|BIGINT\|SMALLINT\|FLOAT\|DOUBLE\|DECIMAL(p,s)\|DATE\|TIMESTAMP)` | `try_to_integer(x)`, …: a blank where the text is not a value. Not on MariaDB and SQLite |
| `OVER (PARTITION BY … ORDER BY … ROWS …)` | `OVER (PARTITION … ORDER … ROWS BETWEEN …)` |

Not expressible, with the reason in the note: the literals `TRUE`/`FALSE`, `CURRENT_TIME`,
`TRY_CAST` to boolean, time or text, `DISTINCT` on anything but `COUNT`, `DATEADD`/`DATEDIFF` of hours, minutes and seconds, `TO_DATE` and
`TO_TIMESTAMP` with a format (the tokens differ), a descending percentile, `RANGE` frames, `NULLS
FIRST/LAST`, mixed `ASC`/`DESC` in one window, and every function koryki does not have (`ANY_VALUE`
...). The names are held against the function catalog of `koryki-core`, so a mapping to a function that
does not exist fails its test.

Tested with `expression_cases.txt` (one Ossie expression and its KQL per line, each also parsed by
the KQL parser) and `l1_functions.txt`, the functions of the L1 specification: every one must occur in
the cases.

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

## Names: KQL's and the database's

KQL has lower-case names only; the database has its own spelling. The catalog keeps both: an entity's
or attribute's name is the KQL name, its `table` or `column` the spelling the database stores.

- The KQL name is the Ossie name in lower case, every character outside `[a-z0-9_]` an underscore
  (`Order Date` is `order_date`). Two names that become one get a number (`order_date_2`); a note says so.
- The stored spelling follows SQL: written without quotes, a name is lower case (every engine reaches its
  own spelling with it); written in quotes (`"Order Date"`) it keeps its case, and the renderer quotes it.
- `schemaPrefix` is one name, the schema. A database in front of it (`db.schema.table`) is not kept:
  the connection says which database.

## Defaults: what a catalog needs and Ossie does not say

- A field without a `datatype` (or an `Opaque` one) is a TEXT column; a note lists them per table.
- Every concept gets a physical type if it has none: `VARCHAR`, `BIGINT`, `DECIMAL(38,9)`, `DOUBLE`,
  `BOOLEAN`, `DATE`, `TIME`, `TIMESTAMP`.
- A field with no `OSSIE_SQL_2026` expression is read from its `ANSI_SQL` one; a note says so.

`ExecutableCatalogTest` converts the examples and queries every entity and link of the result.

## Northwind on every dialect

The Northwind corpus (`koryki-java/northwind`, `fixture/.../ossie/northwind.ossie.yaml`) holds the
Ossie model of Northwind in Layer 1: 15 datasets, 19 relationships, metrics. `NorthwindDialectsTest`
converts it and asks the catalog every entity, every link and every measure, on DuckDB, SQLite, PostgreSQL,
Oracle, MariaDB, Trino, SQL Server and Snowflake: the SQL is rendered for each; the databases (`<dialect>.northwind.url|user|password` in
gradle.properties, the ones core's dialect tests use) are asked, and must give the same rows and the
same measure values. A database that is not configured or not reachable is skipped. DuckDB and SQLite run on a copy of the database in the northwind jars. Each is opened as core's dialect tests open it, with the module's own
database class (session pinned to UTC); Snowflake signs in with `snowflake.privatekey`. A dialect is one
line in the test.
