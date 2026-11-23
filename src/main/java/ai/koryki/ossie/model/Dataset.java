package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** A logical dataset (a fact or dimension table) with its fields and dataset-scoped metrics. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Dataset(
        String name,
        String source,
        @JsonProperty("primary_key") List<String> primaryKey,
        @JsonProperty("unique_keys") List<List<String>> uniqueKeys,
        String description,
        @JsonProperty("ai_context") Object aiContext,
        List<Field> fields,
        List<Metric> metrics,
        @JsonProperty("nonportable_extensions") List<NonportableExtension> nonportableExtensions) {

    public Dataset {
        primaryKey = primaryKey == null ? List.of() : List.copyOf(primaryKey);
        uniqueKeys = uniqueKeys == null ? List.of() : List.copyOf(uniqueKeys);
        fields = fields == null ? List.of() : List.copyOf(fields);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        nonportableExtensions =
                nonportableExtensions == null ? List.of() : List.copyOf(nonportableExtensions);
    }

    public Dataset withMetrics(List<Metric> metrics) {
        return new Dataset(
                name,
                source,
                primaryKey,
                uniqueKeys,
                description,
                aiContext,
                fields,
                metrics,
                nonportableExtensions);
    }
}
