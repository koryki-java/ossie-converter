package ai.koryki.ossie.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/** Vendor-specific state that Ossie carries and does not interpret. */
public record NonportableExtension(
        @JsonProperty("vendor_name") String vendorName, Map<String, Object> data) {

    public NonportableExtension {
        data = data == null ? Map.of() : data;
    }
}
