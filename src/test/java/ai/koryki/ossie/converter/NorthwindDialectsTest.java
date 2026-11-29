package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.koryki.duckdb.DuckdbDatabase;
import ai.koryki.duckdb.DuckdbDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlDialect;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.jdbc.JdbcDatabase;
import ai.koryki.jdbc.ResultProcessor;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.mariadb.MariadbDatabase;
import ai.koryki.mariadb.iql.MariadbDialect;
import ai.koryki.mssql.MssqlDatabase;
import ai.koryki.mssql.iql.MssqlDialect;
import ai.koryki.oracle.OracleDatabase;
import ai.koryki.oracle.iql.OracleDialect;
import ai.koryki.ossie.OssieIO;
import ai.koryki.postgresql.PostgresqlDatabase;
import ai.koryki.postgresql.iql.PostgreSqlDialect;
import ai.koryki.snowflake.SnowflakeDatabase;
import ai.koryki.snowflake.iql.SnowflakeDialect;
import ai.koryki.sqlite.SqliteDatabase;
import ai.koryki.sqlite.iql.SqliteDialect;
import ai.koryki.trino.TrinoDatabase;
import ai.koryki.trino.iql.TrinoDialect;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Ossie's Northwind (Layer 1, in the northwind corpus), converted to a koryki catalog and asked the
 * same questions on every dialect: each entity, each link, each measure.
 *
 * <p>The databases are the ones the dialect modules of core are tested on ({@code
 * <dialect>.northwind.url|user|password} in gradle.properties); one that is not reachable is
 * skipped, and so are all of them if none is. The rows of a query are the same on every dialect
 * that runs it.
 */
class NorthwindDialectsTest {

    private static final ZoneId UTC = ZoneId.of("UTC");

    /**
     * A dialect, and how to reach its Northwind database as core's dialect modules do: the module's
     * own database class around a connection, with the session pinned to UTC. Null if the database
     * is not there.
     */
    private record Dialect(String name, SqlDialect dialect, Callable<JdbcDatabase<?>> open) {}

    private static final List<Dialect> DIALECTS =
            List.of(
                    new Dialect(
                            "duckdb",
                            DuckdbDialect.INSTANCE,
                            () ->
                                    new DuckdbDatabase<ResultProcessor<?>>(
                                            "northwind",
                                            DuckdbDatabase.fromResource(
                                                    "/ai/koryki/duckdb/databases/northwind/northwind.duckdb",
                                                    copy("duckdb")),
                                            UTC)),
                    new Dialect(
                            "sqlite",
                            SqliteDialect.INSTANCE,
                            () ->
                                    new SqliteDatabase<ResultProcessor<?>>(
                                            "northwind",
                                            SqliteDatabase.fromResource(
                                                    "/ai/koryki/sqlite/databases/northwind/northwind.sqlite",
                                                    copy("sqlite"),
                                                    true),
                                            UTC)),
                    new Dialect(
                            "postgresql",
                            PostgreSqlDialect.INSTANCE,
                            () ->
                                    server(
                                            "postgresql",
                                            c ->
                                                    new PostgresqlDatabase<ResultProcessor<?>>(
                                                            "northwind", c, UTC))),
                    new Dialect(
                            "oracle",
                            OracleDialect.INSTANCE,
                            () ->
                                    server(
                                            "oracle",
                                            c ->
                                                    new OracleDatabase<ResultProcessor<?>>(
                                                            "northwind", c, UTC))),
                    new Dialect(
                            "mariadb",
                            MariadbDialect.INSTANCE,
                            () ->
                                    server(
                                            "mariadb",
                                            c ->
                                                    new MariadbDatabase<ResultProcessor<?>>(
                                                            "northwind", c, UTC))),
                    new Dialect(
                            "trino",
                            TrinoDialect.INSTANCE,
                            () ->
                                    server(
                                            "trino",
                                            c ->
                                                    new TrinoDatabase<ResultProcessor<?>>(
                                                            "northwind", c, UTC))),
                    new Dialect(
                            "mssql",
                            MssqlDialect.INSTANCE,
                            () ->
                                    server(
                                            "mssql",
                                            c ->
                                                    new MssqlDatabase<ResultProcessor<?>>(
                                                            "northwind", c, UTC))),
                    new Dialect("snowflake", SnowflakeDialect.INSTANCE, () -> snowflake()));

    /**
     * The file of this process, as core's tests name it: the original in the jar stays as it is.
     */
    private static Path copy(String extension) {
        Path file =
                Path.of(
                        System.getProperty("java.io.tmpdir"),
                        "koryki-ossie-" + ProcessHandle.current().pid() + "." + extension);
        file.toFile().deleteOnExit();
        return file;
    }

    /** Snowflake signs in with the key pair of {@code snowflake.privatekey}. */
    private static JdbcDatabase<?> snowflake() throws Exception {
        String url = System.getProperty("snowflake.northwind.url");
        if (url == null) {
            return null;
        }
        return new SnowflakeDatabase<ResultProcessor<?>>(
                "northwind",
                SnowflakeDatabase.connection(System.getProperty("snowflake.northwind.user"), url),
                UTC);
    }

    /**
     * The database of the dialect's module tests ({@code <dialect>.northwind.url|user|password});
     * null without them.
     */
    private static JdbcDatabase<?> server(
            String name, Function<Connection, JdbcDatabase<?>> database) throws Exception {
        String url = System.getProperty(name + ".northwind.url");
        if (url == null) {
            return null;
        }
        Properties props = new Properties();
        props.setProperty("user", System.getProperty(name + ".northwind.user", ""));
        props.setProperty("password", System.getProperty(name + ".northwind.password", ""));
        return database.apply(DriverManager.getConnection(url, props));
    }

    private static CatalogConversion northwind() throws Exception {
        String root = System.getProperty("test.root");
        assumeTrue(root != null, "no test.root: a checkout of koryki-java/northwind");
        Path file =
                Path.of(root, System.getProperty("test.corpus"), "ossie", "northwind.ossie.yaml");
        assumeTrue(Files.isRegularFile(file), file + " is missing");
        return OssieToCatalog.convert(OssieIO.read(Files.readString(file)));
    }

    private static String sql(SqlDialect dialect, LinkResolver resolver, String kql) {
        return KQLTranspiler.builder(kql, resolver)
                .functions(dialect.getFunctionRenderer())
                .build()
                .getSql(new SqlQueryRenderer(dialect, ZoneId.of("UTC")));
    }

    /** No database: every query is SQL on every dialect. */
    @Test
    void everyQueryRendersOnEveryDialect() throws Exception {
        CatalogConversion c = northwind();
        LinkResolver resolver = new LinkResolver(Locale.ENGLISH, c.schema(), c.model());
        List<String> failures = new ArrayList<>();
        for (ConvertedQueries.Query q : ConvertedQueries.of(c)) {
            if (q.refused() != null) {
                failures.add(q.name() + ": " + q.refused());
                continue;
            }
            for (Dialect d : DIALECTS) {
                try {
                    sql(d.dialect(), resolver, q.kql());
                } catch (RuntimeException e) {
                    failures.add(d.name() + " " + q.name() + ": " + e.getMessage());
                }
            }
        }
        assertEquals(List.of(), failures);
    }

    /** The databases: the rows are there, and they are the same rows on every dialect. */
    @Test
    void theRowsAreTheSameOnEveryDatabase() throws Exception {
        CatalogConversion c = northwind();
        LinkResolver resolver = new LinkResolver(Locale.ENGLISH, c.schema(), c.model());
        List<ConvertedQueries.Query> queries = ConvertedQueries.of(c);

        Map<String, Map<String, String>> results = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (Dialect d : DIALECTS) {
            JdbcDatabase<?> database = open(d);
            if (database == null) {
                continue;
            }
            try {
                Map<String, String> rows = new LinkedHashMap<>();
                for (ConvertedQueries.Query q : queries) {
                    try (Statement st = database.getConnection().createStatement()) {
                        rows.put(q.name(), run(st, sql(d.dialect(), resolver, q.kql())));
                    } catch (Exception e) {
                        failures.add(d.name() + " " + q.name() + ": " + firstLine(e));
                        rows.put(q.name(), "failed");
                        // as core's tests do: roll back, or start the connection again
                        try {
                            database.getConnection().rollback();
                        } catch (SQLException rollback) {
                            database.close();
                            database = open(d);
                        }
                    }
                }
                results.put(d.name(), rows);
            } finally {
                database.close();
            }
        }
        assumeTrue(!results.isEmpty(), "no database is configured or reachable");
        assertEquals(List.of(), failures);

        // the run, in the test report: which databases, and what each query gave
        System.out.println("databases: " + results.keySet());
        for (ConvertedQueries.Query q : queries) {
            System.out.println(q.name() + ": " + results.values().iterator().next().get(q.name()));
        }
        List<String> differences = new ArrayList<>();
        for (ConvertedQueries.Query q : queries) {
            List<String> seen =
                    results.values().stream().map(r -> r.get(q.name())).distinct().toList();
            if (seen.size() > 1) {
                differences.add(q.name() + ": " + seen + " on " + results.keySet());
            }
        }
        assertEquals(List.of(), differences);
    }

    private static JdbcDatabase<?> open(Dialect d) {
        try {
            return d.open().call();
        } catch (Exception e) {
            System.out.println(d.name() + " is not reachable: " + firstLine(e));
            return null;
        }
    }

    /**
     * What to compare: the row count, and for the single row of a measure its values, numbers to
     * cents (the dialects keep different scales, and a float column is off in the last places).
     */
    private static String run(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int rows = 0;
            List<String> first = new ArrayList<>();
            while (rs.next()) {
                rows++;
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    Object value = rs.getObject(i);
                    if (rows == 1) {
                        first.add(
                                value instanceof Number n
                                        ? new BigDecimal(n.toString())
                                                .setScale(2, RoundingMode.HALF_UP)
                                                .toPlainString()
                                        : String.valueOf(value));
                    }
                }
            }
            return rows == 1 && sql.contains("AS m") ? first.toString() : rows + " rows";
        }
    }

    private static String firstLine(Exception e) {
        String m = String.valueOf(e.getMessage());
        int n = m.indexOf('\n');
        return n < 0 ? m : m.substring(0, n);
    }
}
