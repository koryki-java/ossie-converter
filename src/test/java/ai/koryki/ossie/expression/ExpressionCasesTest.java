package ai.koryki.ossie.expression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import ai.koryki.iql.functions.StandardFunctions;
import ai.koryki.kql.KQLReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * {@code expression_cases.txt}: an Ossie expression, and the KQL it becomes or why it cannot. Every
 * KQL is also held against the KQL parser and the function catalog of koryki-core, so that a
 * mapping to a function that does not exist cannot be written down. {@code l1_functions.txt} lists
 * the functions and forms of the L1 specification; each one must occur in the cases.
 */
class ExpressionCasesTest {

    private record Case(String ossie, String expected) {
        boolean problem() {
            return expected.startsWith("!");
        }
    }

    private static List<String> lines(String resource) throws IOException {
        try (InputStream in = ExpressionCasesTest.class.getResourceAsStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .toList();
        }
    }

    private static List<Case> cases() throws IOException {
        return lines("expression_cases.txt").stream()
                .map(
                        l -> {
                            int at = l.indexOf(" ==> ");
                            return new Case(l.substring(0, at), l.substring(at + 5));
                        })
                .toList();
    }

    @TestFactory
    Stream<DynamicTest> everyCaseIsTranslatedAsWritten() throws IOException {
        return cases().stream()
                .map(
                        c ->
                                dynamicTest(
                                        c.ossie(),
                                        () -> {
                                            OssieToKql.Result r = OssieToKql.translate(c.ossie());
                                            if (c.problem()) {
                                                assertFalse(r.ok(), "KQL cannot say it: " + r);
                                                String reasons =
                                                        String.join("; ", r.problems())
                                                                .toLowerCase(Locale.ROOT);
                                                assertTrue(
                                                        reasons.contains(
                                                                c.expected()
                                                                        .substring(1)
                                                                        .toLowerCase(Locale.ROOT)),
                                                        reasons);
                                                return;
                                            }
                                            assertEquals(List.of(), r.problems());
                                            assertEquals(c.expected(), r.kql());
                                            // a value is fetched, a predicate is a filter
                                            String asValue = parses("FETCH " + r.kql());
                                            String asFilter =
                                                    parses("FILTER " + r.kql() + " FETCH x");
                                            assertTrue(
                                                    asValue == null || asFilter == null,
                                                    "KQL does not parse: "
                                                            + r.kql()
                                                            + " ("
                                                            + asValue
                                                            + ")");
                                        }));
    }

    /** Null if KQL parses {@code FIND t x <clause>}, else why not. */
    private static String parses(String clause) {
        try {
            KQLReader reader = new KQLReader("FIND t x " + clause, true);
            reader.getQuery();
            return reader.getPanic().isEmpty() ? null : String.valueOf(reader.getPanic());
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    @Test
    void everyFunctionOfTheSpecificationHasACase() throws IOException {
        String all = String.join("\n", cases().stream().map(Case::ossie).toList());
        List<String> missing =
                lines("l1_functions.txt").stream()
                        .filter(
                                f ->
                                        !Pattern.compile(
                                                        "(?<![A-Za-z_0-9])"
                                                                + f
                                                                + "(?![A-Za-z_0-9])",
                                                        Pattern.CASE_INSENSITIVE)
                                                .matcher(all)
                                                .find())
                        .toList();
        assertEquals(List.of(), missing, "functions of L1 with no case");
    }

    @Test
    void everyRenameLandsOnAFunctionOfKoryki() {
        var known = StandardFunctions.registry().names();
        for (String target : OssieToKql.RENAMES.values()) {
            assertTrue(
                    known.stream().anyMatch(n -> n.equalsIgnoreCase(target))
                            || target.equals("case"),
                    target);
        }
    }
}
