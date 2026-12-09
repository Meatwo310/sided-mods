package net.meatwo310.sidedmods.locator;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;

/**
 * Reads jars in the mods folder. Shared by the locator and the Java agent, so it must not touch any logging or FML
 * classes: the agent runs before either is set up.
 */
final class ModJars {
    private static final String MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final String JAR_SUFFIX = ".jar";

    private ModJars() {}

    /**
     * @return the regular {@code .jar} files directly inside {@code modsDir}, or an empty list if it does not exist.
     */
    static List<Path> list(Path modsDir) throws IOException {
        if (!Files.isDirectory(modsDir)) return List.of();
        try (var files = Files.list(modsDir)) {
            return files
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(JAR_SUFFIX))
                    .filter(Files::isRegularFile)
                    .toList();
        }
    }

    /**
     * Reads the mod ids declared in the jar's {@code neoforge.mods.toml}. Jars without one (plain libraries) yield an
     * empty list.
     */
    static List<String> readModIds(Path jar) throws IOException {
        try (var zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry(MODS_TOML);
            if (entry == null) return List.of();

            Config toml;
            try (var reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                toml = new TomlParser().parse(reader);
            }

            List<?> mods = toml.get("mods");
            if (mods == null) return List.of();

            var modIds = new ArrayList<String>(mods.size());
            for (var mod : mods) {
                if (mod instanceof Config modConfig && modConfig.get("modId") instanceof String modId) {
                    modIds.add(modId);
                }
            }
            return modIds;
        }
    }
}
