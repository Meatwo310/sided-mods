package net.meatwo310.sidedmods.locator;

import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.bootstrap.GraphicsBootstrapperGate;
import net.meatwo310.sidedmods.config.Side;
import net.meatwo310.sidedmods.config.SideRules;
import net.meatwo310.sidedmods.config.SidedModsConfig;
import net.meatwo310.sidedmods.util.ModJars;
import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.ModLoadingIssue;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

public class SidedModsLocator implements IModFileCandidateLocator {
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

        Side side = Side.from(FMLLoader.getDist());
        SideRules rules = config.forSide(side);
        if (rules.mods().isEmpty()) {
            Constants.LOGGER.debug("No {} mods configured, nothing to skip on {}", rules.modsKey(), side);
            return;
        }

        Set<Path> handledByGate = GraphicsBootstrapperGate.handledServiceJars();
        for (Path file : listJars(FMLPaths.MODSDIR.get())) {
            String fileName = file.getFileName().toString();
            Optional<String> match = rules.mods().match(fileName, ModJars.readModIds(file));
            if (match.isEmpty()) continue;

            if (!hideFromLaterLocators(context, file)) {
                if (!handledByGate.contains(file.toAbsolutePath().normalize())) {
                    Constants.LOGGER.warn("{} is a service jar and cannot be skipped by {}; consider listing \"{}\" in {} instead",
                            fileName, rules.modsKey(), match.get(), rules.serviceJarsKey());
                }
                continue;
            }
            Constants.LOGGER.info("Skipping {} ({} \"{}\")", fileName, rules.modsKey(), match.get());
        }
    }

    // Claiming the path here makes later locators, including the mods folder one, skip it.
    private static boolean hideFromLaterLocators(ILaunchContext context, Path file) {
        return context.addLocated(file);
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
