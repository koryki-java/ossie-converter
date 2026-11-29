package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.koryki.iql.DuckdbBaseDialect;
import ai.koryki.iql.LinkResolver;
import ai.koryki.iql.SqlQueryRenderer;
import ai.koryki.kql.KQLTranspiler;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.expression.OssieExpressions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * {@code a || b} is NULL when an operand is, as in SQL: the converted expression is rendered for
 * DuckDB and run on rows with and without a NULL.
 */
class ConcatNullTest {

    private static final String MODEL =
            """
            version: "0.3.0.dev0"
            name: concat_null
            datasets:
              - name: people
                source: people
                primary_key: [id]
                fields:
                  - name: id
                    expression: {sql: id}
                    datatype: Integer
                  - name: first_name
                    expression: {sql: first_name}
                    datatype: String
                  - name: last_name
                    expression: {sql: last_name}
                    datatype: String
            """;

    /** The value of an Ossie expression over {@code people}, for each row by id. */
    private static List<String> run(String ossie) throws Exception {
        CatalogConversion c = OssieToCatalog.convert(OssieIO.read(MODEL));
        String kql =
                "FIND people x FETCH x.id id ASC, "
                        + OssieExpressions.toKql(ossie)
                                .replaceAll("\\b(first_name|last_name)\\b", "x.$1")
                        + " v";
        LinkResolver resolver = new LinkResolver(Locale.ENGLISH, c.schema(), c.model());
        String sql =
                KQLTranspiler.builder(kql, resolver)
                        .build()
                        .getSql(new SqlQueryRenderer(DuckdbBaseDialect.INSTANCE, ZoneId.of("UTC")));
        List<String> values = new ArrayList<>();
        try (Connection con = DriverManager.getConnection("jdbc:duckdb:");
                Statement st = con.createStatement()) {
            st.execute(
                    "CREATE TABLE people AS SELECT * FROM (VALUES"
                            + " (1, 'Ada', 'Lovelace'), (2, 'Alan', NULL),"
                            + " (3, NULL, 'Hopper'), (4, NULL, NULL), (5, 'Grace', 'O''Hopper'))"
                            + " t(id, first_name, last_name)");
            try (ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    values.add(rs.getString(2));
                }
            }
        }
        return values;
    }

    @Test
    void aNullOperandMakesTheJoinNull() throws Exception {
        List<String> values = run("first_name || ' ' || last_name");

        assertEquals(
                java.util.Arrays.asList("Ada Lovelace", null, null, null, "Grace O'Hopper"),
                values);
    }

    @Test
    void aLiteralNeverMakesItNull() throws Exception {
        List<String> values = run("first_name || '!'");

        assertEquals(java.util.Arrays.asList("Ada!", "Alan!", null, null, "Grace!"), values);
    }
}
