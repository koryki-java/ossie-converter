package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** A row-level attribute of a dataset, for grouping, filtering and metric expressions. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Field(
        String name,
        Expression expression,
        Dimension dimension,
        String label,
        String description,
        DataType datatype,
        @JsonProperty("ai_context") Object aiContext,
        @JsonProperty("nonportable_extensions") List<NonportableExtension> nonportableExtensions) {

    public Field {
        nonportableExtensions =
                nonportableExtensions == null ? List.of() : List.copyOf(nonportableExtensions);
    }
}
