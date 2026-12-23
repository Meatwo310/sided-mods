package net.meatwo310.sidedmods.bootstrap;

import cpw.mods.niofs.union.UnionFileSystem;
import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.config.Side;
import net.meatwo310.sidedmods.config.SideRules;
import net.meatwo310.sidedmods.config.SidedModsConfig;
import net.meatwo310.sidedmods.util.ModJars;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.earlywindow.GraphicsBootstrapper;

import java.lang.module.ResolvedModule;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

// FML 4.x runs GraphicsBootstrappers before its side check; this one runs first (see build.gradle.kts).
public class GraphicsBootstrapperGate implements GraphicsBootstrapper {
    private static final String AGENT_JAR_PROPERTY = "sidedmods.agentJar";

    @Override
    public String name() {
        return Constants.MODID;
    }

    @Override
    public void bootstrap(String[] arguments) {
        Optional<Side> side = launchSide(arguments);
        if (side.isEmpty()) return;

        SidedModsConfig config;
        try {
            config = SidedModsConfig.load(FMLPaths.CONFIGDIR.get());
        } catch (Exception e) {
            Constants.LOGGER.error("Failed to load config/{}", SidedModsConfig.FILE_NAME, e);
            return;
        }
        SideRules rules = config.forSide(side.get());
        if (rules.mods().isEmpty() && rules.serviceJars().isEmpty()) return;

        try {
            excludeServiceJars(rules);
        } catch (Throwable t) {
            BootstrapperSkipper.clearPending();
            Constants.LOGGER.error("Failed to exclude service jars", t);
        }
    }

    private static void excludeServiceJars(SideRules rules) throws Throwable {
        ModuleLayer layer = GraphicsBootstrapperGate.class.getModule().getLayer();
        Set<Module> targets = findModulesToExclude(layer, rules);
        if (targets.isEmpty()) return;

        ServicesCatalogAccess catalog = ServicesCatalogAccess.forLayer(layer);
        List<String> earlier = catalog.providersBefore(GraphicsBootstrapper.class.getName(), GraphicsBootstrapperGate.class.getName());
        if (!earlier.isEmpty()) {
            Constants.LOGGER.warn("Bootstrappers ran before {}: {}", Constants.MODID, earlier);
        }

        Map<String, List<String>> removed = catalog.removeServices(targets);
        Constants.LOGGER.info("Removed services: {}", removed);

        List<String> bootstrappers = removed.getOrDefault(GraphicsBootstrapper.class.getName(), List.of());
        if (bootstrappers.isEmpty()) return;
        // The running bootstrapper loop iterates over a snapshot, so removing them from the catalog is not enough.
        BootstrapperSkipper.skip(bootstrappers, agentJar(layer));
        Constants.LOGGER.info("Skipping GraphicsBootstrappers {}", bootstrappers);
    }

    private static Set<Module> findModulesToExclude(ModuleLayer layer, SideRules rules) {
        var targets = new LinkedHashSet<Module>();
        for (ResolvedModule resolved : layer.configuration().modules()) {
            Module module = layer.findModule(resolved.name()).orElseThrow();
            if (module == GraphicsBootstrapperGate.class.getModule()) continue;
            Optional<Path> jar = jarPath(resolved);
            if (jar.isEmpty()) continue;
            Path path = jar.get();
            String fileName = path.getFileName().toString();
            List<String> modIds = ModJars.readModIds(path);
            Optional<String> serviceMatch = rules.serviceJars().match(fileName, modIds);
            if (serviceMatch.isEmpty()) {
                // The locator cannot skip service jars, and this one may crash the launch before the locator runs.
                rules.mods().match(fileName, modIds).ifPresent(entry ->
                        Constants.LOGGER.warn("{} is a service jar and cannot be skipped by {}; consider listing \"{}\" in {} instead",
                                fileName, rules.modsKey(), entry, rules.serviceJarsKey()));
                continue;
            }
            Constants.LOGGER.info("Excluding service jar {} ({} \"{}\")", fileName, rules.serviceJarsKey(), serviceMatch.get());
            targets.add(module);
        }
        return targets;
    }

    private static Optional<Side> launchSide(String[] arguments) {
        List<String> args = Arrays.asList(arguments);
        int index = args.indexOf("--launchTarget");
        if (index < 0 || index + 1 >= args.size()) return Optional.empty();
        String target = args.get(index + 1);
        return Optional.of(target.contains("client") ? Side.CLIENT : Side.SERVER);
    }

    private static Path agentJar(ModuleLayer layer) {
        // Set by development runs, which load this mod from a directory (see build.gradle.kts).
        String developmentJar = System.getProperty(AGENT_JAR_PROPERTY);
        if (developmentJar != null) return Path.of(developmentJar);
        return layer.configuration().findModule(GraphicsBootstrapperGate.class.getModule().getName())
                .flatMap(GraphicsBootstrapperGate::jarPath)
                .orElseThrow(() -> new IllegalStateException(Constants.MODID + " is not running from a jar"));
    }

    private static Optional<Path> jarPath(ResolvedModule module) {
        Optional<URI> location = module.reference().location();
        if (location.isEmpty()) return Optional.empty();
        URI uri = location.get();
        try {
            Path path = Path.of(uri);
            // Do not parse the union URI: it has '!' in the jar path replaced with '_'.
            if (path.getFileSystem() instanceof UnionFileSystem union) path = union.getPrimaryPath();
            path = path.toAbsolutePath().normalize();
            return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
        } catch (Exception e) {
            Constants.LOGGER.debug("Cannot map module {} at {} to a jar", module.name(), uri);
            return Optional.empty();
        }
    }
}
