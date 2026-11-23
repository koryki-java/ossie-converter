package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Optional;

/** One Ossie semantic model document (Layer 1), in the flat core format. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record OssieModel(
        String version,
        String name,
        String description,
        @JsonProperty("ai_context") Object aiContext,
        List<Dataset> datasets,
        List<Relationship> relationships,
        List<Metric> metrics,
        @JsonProperty("nonportable_extensions") List<NonportableExtension> nonportableExtensions) {

    /** The specification version this library reads and writes. */
    public static final String VERSION = "0.3.0.dev0";

    public OssieModel {
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
        relationships = relationships == null ? List.of() : List.copyOf(relationships);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        nonportableExtensions =
                nonportableExtensions == null ? List.of() : List.copyOf(nonportableExtensions);
    }

    /** Dataset by name, compared case-insensitively as unquoted Ossie identifiers are. */
    public Optional<Dataset> dataset(String name) {
        return datasets.stream().filter(d -> d.name().equalsIgnoreCase(name)).findFirst();
    }
}
