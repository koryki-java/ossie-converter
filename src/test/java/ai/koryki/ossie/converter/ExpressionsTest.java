package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.ossie.expression.ExpressionSyntaxException;
import ai.koryki.ossie.expression.OssieExpressions;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExpressionsTest {

    @Test
    void aPlainIdentifierIsAColumn() {
        assertEquals(Optional.of("customer_id"), OssieExpressions.columnName("customer_id"));
        assertEquals(Optional.of("Customer Id"), OssieExpressions.columnName("\"Customer Id\""));
        assertEquals(Optional.of("a\"b"), OssieExpressions.columnName("\"a\"\"b\""));
    }

    @Test
    void anythingElseIsComputed() {
        for (String sql :
                List.of(
                        "a + b",
                        "LOWER(email)",
                        "'x'",
                        "1",
                        "t.col",
                        "(col)",
                        "CASE WHEN a THEN b END")) {
            assertEquals(Optional.empty(), OssieExpressions.columnName(sql), sql);
        }
    }

    @Test
    void syntaxErrorsAreReported() {
        assertFalse(OssieExpressions.isValid("a +"));
        assertTrue(OssieExpressions.isValid("SUM(x) FILTER (WHERE y = 'z')"));
        ExpressionSyntaxException e =
                assertThrows(ExpressionSyntaxException.class, () -> OssieExpressions.parse("a +"));
        assertFalse(e.errors().isEmpty());
    }

    @Test
    void identifiersAreQuotedOnlyWhenNeeded() {
        assertEquals("order_id", OssieExpressions.identifier("order_id"));
        assertEquals("\"Order Id\"", OssieExpressions.identifier("Order Id"));
        assertEquals("\"a.b\"", OssieExpressions.identifier("a.b"));
        assertEquals("\"a\"\"b\"", OssieExpressions.identifier("a\"b"));
    }

    @Test
    void namesAreSplitOutsideQuotes() {
        assertEquals(List.of("tpcds", "public", "t"), OssieExpressions.splitName("tpcds.public.t"));
        assertEquals(List.of("s", "a.b"), OssieExpressions.splitName("s.\"a.b\""));
    }
}
