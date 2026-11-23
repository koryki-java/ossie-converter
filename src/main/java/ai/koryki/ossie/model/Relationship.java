package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * A foreign-key connection from the many side ({@code from}) to the one side ({@code to}). The
 * column lists name <em>fields</em> of the two datasets, in corresponding order.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Relationship(
        String name,
        String from,
        String to,
        @JsonProperty("from_columns") List<String> fromColumns,
        @JsonProperty("to_columns") List<String> toColumns,
        @JsonProperty("ai_context") Object aiContext,
        @JsonProperty("nonportable_extensions") List<NonportableExtension> nonportableExtensions) {

    public Relationship {
        fromColumns = fromColumns == null ? List.of() : List.copyOf(fromColumns);
        toColumns = toColumns == null ? List.of() : List.copyOf(toColumns);
        nonportableExtensions =
                nonportableExtensions == null ? List.of() : List.copyOf(nonportableExtensions);
    }
}
