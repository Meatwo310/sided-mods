package net.meatwo310.sidedmods.config;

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

public record SidedModsConfig(ModSelector clientOnly, ModSelector serverOnly, ModSelector clientOnlyServiceJars, ModSelector serverOnlyServiceJars) {
    public static final String FILE_NAME = Constants.MODID + ".toml";
    public static final String CLIENT_ONLY = "client_only";
    public static final String SERVER_ONLY = "server_only";
    public static final String CLIENT_ONLY_SERVICE_JARS = "client_only_service_jars";
    public static final String SERVER_ONLY_SERVICE_JARS = "server_only_service_jars";

    private static final String DEFAULT_CONTENT = """
            # Entries are mod ids (e.g. "jei") or case-insensitive file name patterns with * and ? (e.g. "jei-*.jar").

            # Skipped on dedicated servers.
            %s = []

            # Skipped on clients.
            %s = []

            # Jars that provide FML services, which the lists above cannot skip (e.g. "sodium-neoforge-*.jar").
            # Relies on internal APIs; on failure the jar loads as usual.
            %s = []
            %s = []
            """.formatted(CLIENT_ONLY, SERVER_ONLY, CLIENT_ONLY_SERVICE_JARS, SERVER_ONLY_SERVICE_JARS);

    // Read directly: NeoForge's config system is not available this early.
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

    public SideRules forSide(Side side) {
        return switch (side) {
            case CLIENT -> new SideRules(serverOnly, SERVER_ONLY, serverOnlyServiceJars, SERVER_ONLY_SERVICE_JARS);
            case SERVER -> new SideRules(clientOnly, CLIENT_ONLY, clientOnlyServiceJars, CLIENT_ONLY_SERVICE_JARS);
        };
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
