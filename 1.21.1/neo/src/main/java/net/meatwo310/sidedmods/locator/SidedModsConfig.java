package net.meatwo310.sidedmods.locator;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.ModSelector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code config/sidedmods.toml}. Read directly with NightConfig, because the locator runs long before
 * NeoForge's config system is available.
 */
public record SidedModsConfig(ModSelector clientOnly, ModSelector serverOnly, ModSelector clientOnlyServiceJars, ModSelector serverOnlyServiceJars) {
    public static final String FILE_NAME = Constants.MODID + ".toml";
    public static final String CLIENT_ONLY = "client_only";
    public static final String SERVER_ONLY = "server_only";
    public static final String CLIENT_ONLY_SERVICE_JARS = "client_only_service_jars";
    public static final String SERVER_ONLY_SERVICE_JARS = "server_only_service_jars";

    private static final String DEFAULT_CONTENT = """
            # Sided Mods configuration
            #
            # Each entry is either a mod id or a file name pattern:
            #   - A mod id (e.g. "jei") matches every jar in the mods folder that declares that mod id
            #     in its META-INF/neoforge.mods.toml.
            #   - Anything else is a case-insensitive file name pattern, where * matches any characters
            #     and ? matches a single character (e.g. "jei-*.jar").
            #
            # Mods that should only be loaded on the physical client (skipped on dedicated servers).
            client_only = []

            # Mods that should only be loaded on the physical (dedicated) server (skipped on clients).
            server_only = []

            # Jars that provide FML services are loaded before mods are filtered, so the lists above
            # cannot skip them. List them here instead, usually by file name (e.g. "sodium-neoforge-*.jar"):
            # their services are removed, which also stops the mods they add.
            # This relies on internal Java APIs; if it fails, an error is logged and the jar loads as usual.
            client_only_service_jars = []
            server_only_service_jars = []
            """;

    public static SidedModsConfig load(Path configDir) throws IOException {
        var file = configDir.resolve(FILE_NAME);
        if (Files.notExists(file)) {
            Files.createDirectories(configDir);
            Files.writeString(file, DEFAULT_CONTENT, StandardCharsets.UTF_8);
        }

        CommentedConfig config;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            config = new TomlParser().parse(reader);
        }

        return new SidedModsConfig(
                ModSelector.of(readStringList(config, CLIENT_ONLY)),
                ModSelector.of(readStringList(config, SERVER_ONLY)),
                ModSelector.of(readStringList(config, CLIENT_ONLY_SERVICE_JARS)),
                ModSelector.of(readStringList(config, SERVER_ONLY_SERVICE_JARS)));
    }

    private static List<String> readStringList(CommentedConfig config, String key) {
        Object value = config.get(key);
        if (value == null) return List.of();
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("'" + key + "' in " + FILE_NAME + " must be a list of strings");
        }

        var result = new ArrayList<String>(list.size());
        for (var element : list) {
            if (!(element instanceof String string)) {
                throw new IllegalArgumentException("'" + key + "' in " + FILE_NAME + " must only contain strings, found: " + element);
            }
            result.add(string);
        }
        return result;
    }
}
