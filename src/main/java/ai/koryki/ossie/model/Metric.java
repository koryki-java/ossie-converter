package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** A named aggregation, scoped to one dataset or to the whole model. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Metric(
        String name,
        Expression expression,
        String description,
        DataType datatype,
        @JsonProperty("ai_context") Object aiContext,
        @JsonProperty("nonportable_extensions") List<NonportableExtension> nonportableExtensions) {

    public Metric {
        nonportableExtensions =
                nonportableExtensions == null ? List.of() : List.copyOf(nonportableExtensions);
    }
}
