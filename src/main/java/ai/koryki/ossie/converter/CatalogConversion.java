package ai.koryki.ossie.converter;

import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.measure.catalog.MeasureCatalog;
import java.util.List;

/**
 * The koryki catalog derived from an Ossie model: the physical {@link Schema} (tables, columns,
 * keys, relations), the semantic {@link Model} (entities, attributes, links) that names them, and
 * the {@link MeasureCatalog} with the metrics that are one aggregate over one dataset.
 *
 * @param notes what the catalog cannot represent and was therefore left out
 */
public record CatalogConversion(
        Schema schema, Model model, MeasureCatalog measures, List<String> notes) {}
