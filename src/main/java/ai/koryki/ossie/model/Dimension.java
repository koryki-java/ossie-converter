package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Dimension metadata of a field; {@code is_time} is a role marker, independent of the type. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Dimension(@JsonProperty("is_time") Boolean isTime) {}
