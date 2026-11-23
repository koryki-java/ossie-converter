package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/** An expression in one named dialect, next to the portable {@code sql} form. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record DialectExpression(String dialect, String expression) {}
