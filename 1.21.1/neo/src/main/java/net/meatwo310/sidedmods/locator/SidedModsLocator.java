package net.meatwo310.sidedmods.locator;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.ModSelector;
import net.meatwo310.sidedmods.bootstrap.GraphicsBootstrapperGate;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;

public class SidedModsLocator implements IModFileCandidateLocator {
    private static final String MODS_TOML = "META-INF/neoforge.mods.toml";
    private static final String JAR_SUFFIX = ".jar";

    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        SidedModsConfig config;
        try {
            config = SidedModsConfig.load(FMLPaths.CONFIGDIR.get());
        } catch (Exception e) {
            throw new ModLoadingException(ModLoadingIssue.error(
                    "fml.modloadingissue.technical_error",
                    "Failed to load config/" + SidedModsConfig.FILE_NAME + ": " + e.getMessage()).withCause(e));
        }

        var dist = FMLLoader.getDist();
        var excluded = dist == Dist.CLIENT ? config.serverOnly() : config.clientOnly();
        var excludedKey = dist == Dist.CLIENT ? SidedModsConfig.SERVER_ONLY : SidedModsConfig.CLIENT_ONLY;
        if (excluded.isEmpty()) {
            Constants.LOGGER.debug("No {} mods configured, nothing to skip on {}", excludedKey, dist);
            return;
        }

        for (var file : listJars(FMLPaths.MODSDIR.get())) {
            var fileName = file.getFileName().toString();
            var match = excluded.match(fileName, readModIds(file));
            if (match.isEmpty()) continue;

            if (context.addLocated(file)) {
                Constants.LOGGER.info("Skipping {} ({} \"{}\")", fileName, excludedKey, match.get());
            } else if (!GraphicsBootstrapperGate.excludedServiceJars().contains(file.toAbsolutePath().normalize())) {
                var serviceKey = dist == Dist.CLIENT ? SidedModsConfig.SERVER_ONLY_SERVICE_JARS : SidedModsConfig.CLIENT_ONLY_SERVICE_JARS;
                Constants.LOGGER.warn("{} is a service jar and cannot be skipped by {}; consider listing \"{}\" in {} instead", fileName, excludedKey, match.get(), serviceKey);
            }
        }
    }

    private static List<Path> listJars(Path modsDir) {
        if (!Files.isDirectory(modsDir)) return List.of();
        try (var files = Files.list(modsDir)) {
            return files
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(JAR_SUFFIX))
                    .filter(Files::isRegularFile)
                    .toList();
        } catch (IOException e) {
            Constants.LOGGER.error("Failed to list {}", modsDir, e);
            return List.of();
        }
    }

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

    @Override
    public int getPriority() {
        // Before the mods-folder locator.
        return HIGHEST_SYSTEM_PRIORITY + 1000;
    }

    @Override
    public String toString() {
        return Constants.MODID + " side filter";
    }
}
