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

/**
 * Hides mod jars in the mods folder that must not be loaded on the current physical side.
 * <p>
 * This locator never adds mods itself. It runs before the built-in mods folder locator and marks the excluded jars
 * as already located via {@link ILaunchContext#addLocated(Path)}, which makes every later locator skip them.
 */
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
        // On the client, server-only mods are skipped and vice versa.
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
                Constants.LOGGER.info("Skipping {} on physical {} (matched {} entry \"{}\")", fileName, dist, excludedKey, match.get());
            } else if (GraphicsBootstrapperGate.excludedServiceJars().contains(file.toAbsolutePath().normalize())) {
                Constants.LOGGER.debug("{} is a service jar whose services were already removed", fileName);
            } else {
                // Already claimed earlier: a jar providing FML services, which lives in the SERVICE layer.
                var serviceKey = dist == Dist.CLIENT ? SidedModsConfig.SERVER_ONLY_SERVICE_JARS : SidedModsConfig.CLIENT_ONLY_SERVICE_JARS;
                Constants.LOGGER.warn("Cannot skip {} on physical {}: it provides FML services and was loaded before {} ran. List it in {} instead",
                        fileName, dist, Constants.MODID, serviceKey);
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

    /**
     * Reads the mod ids declared in the jar's {@code neoforge.mods.toml}. Jars without one (plain libraries) or
     * unreadable jars yield an empty list; they can still be matched by file name.
     */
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
            Constants.LOGGER.warn("Failed to read mod ids from {}; it can only be matched by file name", jar.getFileName(), e);
            return List.of();
        }
    }

    @Override
    public int getPriority() {
        // Must run before the built-in mods folder locator (default priority) and every other locator.
        return HIGHEST_SYSTEM_PRIORITY + 1000;
    }

    @Override
    public String toString() {
        return Constants.MODID + " side filter";
    }
}
