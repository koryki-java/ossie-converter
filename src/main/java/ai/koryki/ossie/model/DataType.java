package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** The logical value type of a field or metric, as the Ossie specification names it. */
public enum DataType {
    STRING("String"),
    INTEGER("Integer"),
    DECIMAL("Decimal"),
    FLOAT("Float"),
    BOOLEAN("Boolean"),
    DATE("Date"),
    TIME("Time"),
    DATE_TIME("DateTime"),
    DATE_TIME_TZ("DateTimeTz"),
    OPAQUE("Opaque");

    private final String label;

    DataType(String label) {
        this.label = label;
    }

    @JsonValue
    public String label() {
        return label;
    }

    @JsonCreator
    public static DataType of(String label) {
        for (DataType t : values()) {
            if (t.label.equals(label)) {
                return t;
            }
        }
        throw new IllegalArgumentException("unknown Ossie data type '" + label + "'");
    }
}
