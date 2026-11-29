package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.koryki.iql.DuckdbBaseDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlDialect;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.oracle.iql.OracleDialect;
import ai.koryki.ossie.OssieIO;
import ai.koryki.postgresql.iql.PostgreSqlDialect;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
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

    private record Dialect(String name, SqlDialect dialect) {}

    private static final List<Dialect> DIALECTS =
            List.of(
                    new Dialect("duckdb", DuckdbBaseDialect.INSTANCE),
                    new Dialect("postgresql", PostgreSqlDialect.INSTANCE),
                    new Dialect("oracle", OracleDialect.INSTANCE));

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
            Connection connection = connect(d.name());
            if (connection == null) {
                continue;
            }
            try (connection) {
                Map<String, String> rows = new LinkedHashMap<>();
                for (ConvertedQueries.Query q : queries) {
                    try (Statement st = connection.createStatement()) {
                        rows.put(q.name(), run(st, sql(d.dialect(), resolver, q.kql())));
                    } catch (Exception e) {
                        failures.add(d.name() + " " + q.name() + ": " + firstLine(e));
                        rows.put(q.name(), "failed");
                    }
                }
                results.put(d.name(), rows);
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

    private static Connection connect(String name) {
        String url = System.getProperty(name + ".northwind.url");
        if (url == null) {
            return null;
        }
        Properties props = new Properties();
        props.setProperty("user", System.getProperty(name + ".northwind.user", ""));
        props.setProperty("password", System.getProperty(name + ".northwind.password", ""));
        try {
            return DriverManager.getConnection(url, props);
        } catch (Exception e) {
            System.out.println(name + " is not reachable: " + firstLine(e));
            return null;
        }
    }

    /**
     * What to compare: the row count, and for the single row of a measure its values, numbers to
     * four decimals (the dialects keep different scales).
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
                                                .setScale(4, RoundingMode.HALF_UP)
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
