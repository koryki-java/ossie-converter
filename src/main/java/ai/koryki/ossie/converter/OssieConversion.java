package ai.koryki.ossie.converter;

import ai.koryki.ossie.model.OssieModel;
import java.util.List;

/**
 * An Ossie model derived from a koryki catalog.
 *
 * @param notes what could not be carried over and was therefore left out
 */
public record OssieConversion(OssieModel model, List<String> notes) {}
