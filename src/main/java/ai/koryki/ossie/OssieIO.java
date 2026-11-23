package ai.koryki.ossie;

import ai.koryki.ossie.model.OssieModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLWriteFeature;

/** Reads and writes Ossie model documents, as YAML or JSON. */
public final class OssieIO {

    // YAML is a superset of JSON, so one reader takes both.
    private static final ObjectMapper YAML =
            YAMLMapper.builder()
                    .disable(YAMLWriteFeature.WRITE_DOC_START_MARKER)
                    .enable(YAMLWriteFeature.MINIMIZE_QUOTES)
                    .enable(YAMLWriteFeature.ALWAYS_QUOTE_NUMBERS_AS_STRINGS)
                    .build();

    private static final ObjectMapper JSON =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private OssieIO() {}

    /** Reads a document in YAML or JSON. */
    public static OssieModel read(String text) {
        return YAML.readValue(text, OssieModel.class);
    }

    public static OssieModel read(Path file) {
        try {
            return read(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String toYaml(OssieModel model) {
        return YAML.writeValueAsString(model);
    }

    public static String toJson(OssieModel model) {
        return JSON.writeValueAsString(model);
    }

    public static void write(OssieModel model, Path file) {
        try {
            String text =
                    file.getFileName().toString().endsWith(".json") ? toJson(model) : toYaml(model);
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
