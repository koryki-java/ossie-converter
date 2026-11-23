package ai.koryki.ossie.converter;

import ai.koryki.catalog.SchemaModule;
import ai.koryki.ossie.model.NonportableExtension;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the koryki catalog has and Ossie has not, kept in {@code nonportable_extensions} under the
 * vendor {@code KORYKI}, so that catalog to Ossie to catalog loses nothing: labels, comments,
 * concepts, notions, nullability, indexes, links and so on. The catalog objects are written as they
 * are (by the catalog's own JSON mapping), minus what Ossie says itself.
 *
 * <p>Where the converter fills an Ossie {@code description} from a comment or label, the stash
 * records the original description, see {@link #describe} and {@link #restoreDescription}.
 */
final class KorykiStash {

    static final String VENDOR = "KORYKI";

    private static final ObjectMapper JSON =
            JsonMapper.builder()
                    .addModule(new SchemaModule())
                    .changeDefaultPropertyInclusion(
                            i -> i.withValueInclusion(JsonInclude.Include.NON_DEFAULT))
                    .build();

    private KorykiStash() {}

    /** The bean as a map, without the named properties and without empty values. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object bean, String... drop) {
        Map<String, Object> m = new LinkedHashMap<>(JSON.convertValue(bean, Map.class));
        for (String d : drop) {
            m.remove(d);
        }
        m.values()
                .removeIf(
                        v ->
                                v == null
                                        || (v instanceof Collection<?> c && c.isEmpty())
                                        || (v instanceof Map<?, ?> x && x.isEmpty()));
        return m;
    }

    static <T> T bean(Map<String, Object> map, Class<T> type) {
        return JSON.convertValue(map, type);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> sub(Map<String, Object> map, String key) {
        return map.get(key) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> map, String key) {
        return map.get(key) instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    /** The data of the KORYKI entries of an object, merged. */
    static Map<String, Object> read(List<NonportableExtension> extensions) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (NonportableExtension e : extensions) {
            if (VENDOR.equalsIgnoreCase(e.vendorName())) {
                data.putAll(e.data());
            }
        }
        return data;
    }

    /** The extension list for the data: empty if there is none. */
    static List<NonportableExtension> write(Map<String, Object> data) {
        return data.isEmpty() ? List.of() : List.of(new NonportableExtension(VENDOR, data));
    }

    static void put(Map<String, Object> data, String key, Object value) {
        if (value != null
                && !(value instanceof Collection<?> c && c.isEmpty())
                && !(value instanceof Map<?, ?> m && m.isEmpty())) {
            data.put(key, value);
        }
    }

    /**
     * Notes the original description where it is not the one exported to Ossie: an empty string for
     * none.
     */
    static void describe(Map<String, Object> stash, String original, String exported) {
        if (Objects.equals(original, exported)) {
            stash.remove("description");
            stash.remove("descriptionExported");
        } else {
            stash.put("description", original == null ? "" : original);
            stash.put("descriptionExported", exported);
        }
    }

    /**
     * The description to restore: the one the stash records if Ossie still has the description that
     * was exported, else the one Ossie has.
     */
    static String restoreDescription(Map<String, Object> stash, String ossie) {
        Object d = stash.get("description");
        // the stash speaks for the description it exported; a changed one is Ossie's own
        if (d == null || !Objects.equals(ossie, stash.get("descriptionExported"))) {
            return ossie;
        }
        return d.toString().isEmpty() ? null : d.toString();
    }

    static String first(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c;
            }
        }
        return null;
    }

    static <T> List<T> beans(List<Map<String, Object>> maps, Class<T> type) {
        List<T> beans = new ArrayList<>();
        maps.forEach(m -> beans.add(bean(m, type)));
        return beans;
    }
}
