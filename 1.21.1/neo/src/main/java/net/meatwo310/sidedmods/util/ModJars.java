package net.meatwo310.sidedmods.util;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import net.meatwo310.sidedmods.Constants;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

public final class ModJars {
    private static final String MODS_TOML = "META-INF/neoforge.mods.toml";

    private ModJars() {}

    public static List<String> readModIds(Path jar) {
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
        } catch (Exception e) {
            Constants.LOGGER.warn("Failed to read mod ids from {}", jar.getFileName(), e);
            return List.of();
        }
    }
}
