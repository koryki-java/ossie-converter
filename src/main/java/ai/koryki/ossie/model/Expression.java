package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Optional;

/**
 * An expression: the portable {@code OSSIE_SQL_2026} form in {@code sql}, and optionally variants
 * for other dialects. At least one of the two is present.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Expression(String sql, List<DialectExpression> dialects) {

    public static final String PORTABLE_DIALECT = "OSSIE_SQL_2026";

    public Expression {
        dialects = dialects == null ? List.of() : List.copyOf(dialects);
    }

    public static Expression of(String sql) {
        return new Expression(sql, List.of());
    }

    /**
     * The OSSIE_SQL_2026 form: the top-level {@code sql}, which is authoritative if both are given,
     * else the {@code OSSIE_SQL_2026} entry of {@code dialects}.
     */
    public Optional<String> portable() {
        if (sql != null && !sql.isBlank()) {
            return Optional.of(sql);
        }
        return dialects.stream()
                .filter(d -> PORTABLE_DIALECT.equalsIgnoreCase(d.dialect()))
                .map(DialectExpression::expression)
                .filter(e -> e != null && !e.isBlank())
                .findFirst();
    }

    public static final String FALLBACK_DIALECT = "ANSI_SQL";

    /**
     * What a converter can read: the portable form, else the {@code ANSI_SQL} entry of {@code
     * dialects}, the nearest to it.
     */
    public Optional<String> convertible() {
        return portable()
                .or(
                        () ->
                                dialects.stream()
                                        .filter(d -> FALLBACK_DIALECT.equalsIgnoreCase(d.dialect()))
                                        .map(DialectExpression::expression)
                                        .filter(e -> e != null && !e.isBlank())
                                        .findFirst());
    }
}
