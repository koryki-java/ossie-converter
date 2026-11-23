package ai.koryki.ossie.converter;

import ai.koryki.catalog.schema.Concept;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.ossie.model.DataType;

/**
 * Ossie {@code datatype} and the type of a koryki concept: {@code typeFamily}, and for a time with
 * a zone the encoding {@code INSTANT} (the encodings of docs/TEMPORAL.md: none is a naive
 * timestamp). What Ossie has no type for ({@code BLOB}, {@code INTERVAL}, {@code JSON}, {@code
 * UUID}, {@code ARRAY}, {@code STRUCT}, {@code MAP}) is {@code Opaque}; {@code Opaque} has no
 * concept.
 */
final class TypeMapping {

    static final String INSTANT = "INSTANT";

    private TypeMapping() {}

    /** The concept that says only the type, or null for {@code Opaque} and for no type. */
    static Concept concept(DataType type) {
        String family = typeFamily(type);
        if (family == null) {
            return null;
        }
        Concept concept = new Concept();
        concept.setTypeFamily(family);
        if (type == DataType.DATE_TIME_TZ) {
            concept.setTypeEncoding(INSTANT);
        }
        return concept;
    }

    static String typeFamily(DataType type) {
        return switch (type) {
            case STRING -> "TEXT";
            case INTEGER -> "INTEGER";
            case DECIMAL -> "DECIMAL";
            case FLOAT -> "FLOAT";
            case BOOLEAN -> "BOOLEAN";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATE_TIME, DATE_TIME_TZ -> "TIMESTAMP";
            case OPAQUE -> null;
        };
    }

    /** The Ossie type of a concept; null if it says no type. */
    static DataType dataType(Concept concept) {
        if (concept == null || concept.getTypeFamily() == null) {
            return null;
        }
        String encoding = concept.getTypeEncoding();
        return switch (concept.getTypeFamily()) {
            case "TEXT" -> DataType.STRING;
            case "INTEGER" -> DataType.INTEGER;
            case "DECIMAL" -> DataType.DECIMAL;
            case "FLOAT" -> DataType.FLOAT;
            case "BOOLEAN" -> DataType.BOOLEAN;
            case "DATE" -> DataType.DATE;
            case "TIME" -> DataType.TIME;
            case "TIMESTAMP" ->
                    encoding != null && (encoding.equals(INSTANT) || encoding.startsWith("EPOCH"))
                            ? DataType.DATE_TIME_TZ
                            : DataType.DATE_TIME;
            default -> DataType.OPAQUE;
        };
    }

    /** The concept of the column itself, or the shared one it names. */
    static Concept of(ai.koryki.catalog.schema.Column column, Schema schema) {
        if (column.getConcept() != null) {
            return column.getConcept();
        }
        return column.getConceptRef() != null && schema.getConcepts() != null
                ? schema.getConcepts().get(column.getConceptRef())
                : null;
    }
}
