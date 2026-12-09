package net.meatwo310.sidedmods.locator;

import net.meatwo310.sidedmods.Constants;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

import java.nio.file.Path;
import java.util.List;

/**
 * Hides mod jars in the mods folder that must not be loaded on the current physical side.
 * <p>
 * This locator never adds mods itself. It runs before the built-in mods folder locator and marks the excluded jars
 * as already located via {@link ILaunchContext#addLocated(Path)}, which makes every later locator skip them.
 */
public class SidedModsLocator implements IModFileCandidateLocator {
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
            } else {
                // Already claimed earlier: a jar providing FML services, loaded into the service layer before any
                // locator runs. Only the Java agent can keep it out.
                Constants.LOGGER.warn("Cannot skip {} on physical {}: it provides FML services and was loaded before {} ran. "
                                + "Start the game with -javaagent:<path to the {} jar> to skip it as well",
                        fileName, dist, Constants.MODID, Constants.MODID);
            }
        }
    }

    private static List<Path> listJars(Path modsDir) {
        try {
            return ModJars.list(modsDir);
        } catch (Exception e) {
            Constants.LOGGER.error("Failed to list {}", modsDir, e);
            return List.of();
        }
    }

    /**
     * Unreadable jars yield an empty list; they can still be matched by file name.
     */
    private static List<String> readModIds(Path jar) {
        try {
            return ModJars.readModIds(jar);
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
