package ai.koryki.ossie.converter;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.koryki.catalog.CatalogLoader;
import ai.koryki.catalog.Util;
import ai.koryki.catalog.domain.Model;
import ai.koryki.catalog.schema.Schema;
import ai.koryki.measure.catalog.MeasureCatalog;
import ai.koryki.measure.catalog.MeasureCatalogLoader;
import ai.koryki.ossie.OssieIO;
import ai.koryki.ossie.model.OssieModel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Writes the converted files to {@code build/converted/<sample>/}, to compare by hand. The checks
 * are only that something was written; the conversions are tested elsewhere.
 */
class SamplesTest {

    private static final Path OUT = Path.of("build", "converted");

    @ParameterizedTest
    @MethodSource("ai.koryki.ossie.converter.ConverterTest#examples")
    void ossieToCatalogAndBack(String file) throws IOException {
        String name = file.replace(".yaml", "");
        Path dir = Files.createDirectories(OUT.resolve(name));
        String text;
        try (InputStream in = ConverterTest.class.getResourceAsStream(file)) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.writeString(dir.resolve("1-ossie-original.yaml"), text);
        OssieModel ossie = OssieIO.read(text);

        CatalogConversion c = OssieToCatalog.convert(ossie);
        Util.write(c.schema(), dir.resolve("2-catalog-schema.json").toFile());
        Util.write(c.model(), dir.resolve("2-catalog-model.json").toFile());
        MeasureCatalogLoader.write(c.measures(), dir.resolve("2-catalog-measures.json").toFile());
        Files.writeString(dir.resolve("2-catalog-notes.txt"), String.join("\n", c.notes()) + "\n");

        OssieConversion back = CatalogToOssie.convert(c.schema(), c.model(), c.measures());
        OssieIO.write(back.model(), dir.resolve("3-ossie-back.yaml"));
        Files.writeString(
                dir.resolve("3-ossie-back-notes.txt"), String.join("\n", back.notes()) + "\n");
        assertTrue(Files.exists(dir.resolve("3-ossie-back.yaml")));
    }

    @Test
    void northwindToOssieAndBack() throws IOException {
        String root = "/ai/koryki/databases/northwind";
        Path dir = Files.createDirectories(OUT.resolve("northwind"));
        Schema schema = CatalogLoader.db(root);
        Model model = CatalogLoader.model(root + "/model", Locale.ENGLISH);
        MeasureCatalog measures;
        try (InputStream in = getClass().getResourceAsStream(root + "/measures.json")) {
            measures = MeasureCatalogLoader.read(in, schema);
        }
        Util.write(schema, dir.resolve("1-catalog-schema.json").toFile());
        Util.write(model, dir.resolve("1-catalog-model.json").toFile());
        MeasureCatalogLoader.write(measures, dir.resolve("1-catalog-measures.json").toFile());

        OssieConversion o = CatalogToOssie.convert(schema, model, measures);
        OssieIO.write(o.model(), dir.resolve("2-ossie.yaml"));
        Files.writeString(dir.resolve("2-ossie-notes.txt"), String.join("\n", o.notes()) + "\n");
        // the same without model and measures: the default of the schema alone
        OssieIO.write(
                CatalogToOssie.convert(schema, null).model(),
                dir.resolve("2-ossie-schema-only.yaml"));

        CatalogConversion back = OssieToCatalog.convert(OssieIO.read(OssieIO.toYaml(o.model())));
        Util.write(back.schema(), dir.resolve("3-catalog-schema-back.json").toFile());
        Util.write(back.model(), dir.resolve("3-catalog-model-back.json").toFile());
        MeasureCatalogLoader.write(
                back.measures(), dir.resolve("3-catalog-measures-back.json").toFile());
        assertTrue(Files.exists(dir.resolve("3-catalog-schema-back.json")));
    }
}
