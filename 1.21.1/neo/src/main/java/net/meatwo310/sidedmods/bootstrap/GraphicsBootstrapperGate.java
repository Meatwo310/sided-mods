package net.meatwo310.sidedmods.bootstrap;

import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.ModSelector;
import net.meatwo310.sidedmods.locator.SidedModsConfig;
import net.meatwo310.sidedmods.locator.SidedModsLocator;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.earlywindow.GraphicsBootstrapper;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import sun.misc.Unsafe;

import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.module.ResolvedModule;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

/**
 * Excludes the jars listed in {@code client_only_service_jars} / {@code server_only_service_jars}: jars that provide FML services (and so live in the SERVICE layer before any locator runs).
 * <p>
 * Runs as the first {@link GraphicsBootstrapper}, because this jar's module name has a {@code String.hashCode()} of 0
 * and so comes first in the SERVICE layer's service catalog (see the jar manifest in build.gradle.kts). For every
 * other module in that layer whose jar matches the excluded list:
 * <ol>
 *     <li>Its service providers are removed from the layer's {@code ServicesCatalog} (a JDK internal, reached through
 *     {@code IMPL_LOOKUP}). Every later {@code ServiceLoader} lookup in the layer, such as FML's locators and readers
 *     or ModLauncher's transformation services, then no longer sees them.</li>
 *     <li>The GraphicsBootstrapper loop that is running right now iterates over a snapshot, so if the module also
 *     provides GraphicsBootstrappers, {@code ImmediateWindowHandler} is redefined (through {@link Instrumentation}
 *     obtained with {@code InstrumentationImpl.loadAgent}) to return early for those classes.</li>
 * </ol>
 * The module itself stays in the layer; only its services are gone. Any failure is logged and the launch continues.
 */
public class GraphicsBootstrapperGate implements GraphicsBootstrapper {
    private static final String SKIP_PROPERTY = "sidedmods.skippedGraphicsBootstrappers";
    private static final String IMMEDIATE_WINDOW_HANDLER = "net.neoforged.fml.loading.ImmediateWindowHandler";
    private static final String AGENT = "net.meatwo310.sidedmods.bootstrap.agent.InstrumentationReceiver";
    private static final String GRAPHICS_BOOTSTRAPPER = Type.getInternalName(GraphicsBootstrapper.class);

    private static volatile Set<Path> excludedServiceJars = Set.of();

    /** Jars whose services this class removed, so the locator does not warn about them again. */
    public static Set<Path> excludedServiceJars() {
        return excludedServiceJars;
    }

    @Override
    public String name() {
        return Constants.MODID;
    }

    @Override
    public void bootstrap(String[] arguments) {
        var client = isClientLaunch(arguments);
        if (client.isEmpty()) return;

        SidedModsConfig config;
        try {
            config = SidedModsConfig.load(FMLPaths.CONFIGDIR.get());
        } catch (Exception e) {
            Constants.LOGGER.error("Failed to load config/{}; not excluding service jars", SidedModsConfig.FILE_NAME, e);
            return;
        }
        var excluded = client.get() ? config.serverOnlyServiceJars() : config.clientOnlyServiceJars();
        var excludedKey = client.get() ? SidedModsConfig.SERVER_ONLY_SERVICE_JARS : SidedModsConfig.CLIENT_ONLY_SERVICE_JARS;
        var plain = client.get() ? config.serverOnly() : config.clientOnly();
        var plainKey = client.get() ? SidedModsConfig.SERVER_ONLY : SidedModsConfig.CLIENT_ONLY;
        if (excluded.isEmpty() && plain.isEmpty()) return;

        try {
            exclude(excluded, excludedKey, plain, plainKey, client.get() ? "client" : "server");
        } catch (Throwable t) {
            System.clearProperty(SKIP_PROPERTY);
            Constants.LOGGER.error("Failed to exclude service jars; they will be loaded as usual", t);
        }
    }

    private void exclude(ModSelector excluded, String excludedKey, ModSelector plain, String plainKey, String side) throws Throwable {
        var layer = getClass().getModule().getLayer();
        var targets = new LinkedHashMap<Module, Path>();
        for (ResolvedModule resolved : layer.configuration().modules()) {
            var module = layer.findModule(resolved.name()).orElseThrow();
            if (module == getClass().getModule()) continue;
            var jar = jarPath(resolved);
            if (jar.isEmpty()) continue;
            var fileName = jar.get().getFileName().toString();
            var modIds = SidedModsLocator.readModIds(jar.get());
            var match = excluded.match(fileName, modIds);
            if (match.isEmpty()) {
                // The locator cannot skip service jars, and this one may crash the launch before the locator runs.
                plain.match(fileName, modIds).ifPresent(entry -> Constants.LOGGER.warn(
                        "{} provides FML services, so the {} entry \"{}\" cannot skip it. List it in {} instead",
                        fileName, plainKey, entry, excludedKey));
                continue;
            }
            Constants.LOGGER.info("Excluding service jar {} on physical {} (matched {} entry \"{}\")", fileName, side, excludedKey, match.get());
            targets.put(module, jar.get());
        }
        if (targets.isEmpty()) return;

        var lookup = implLookup();
        var removed = removeServices(lookup, layer, targets.keySet());
        excludedServiceJars = Set.copyOf(targets.values());
        Constants.LOGGER.info("Removed services: {}", removed);

        // Bootstrappers of the excluded modules are still in the snapshot the running loop iterates over.
        var bootstrappers = removed.getOrDefault(GraphicsBootstrapper.class.getName(), List.of());
        if (bootstrappers.isEmpty()) return;
        System.setProperty(SKIP_PROPERTY, bootstrappers.stream().collect(Collectors.joining("\n", "\n", "\n")));
        var handler = Class.forName(IMMEDIATE_WINDOW_HANDLER, false, GraphicsBootstrapper.class.getClassLoader());
        byte[] original;
        try (InputStream in = handler.getResourceAsStream(handler.getSimpleName() + ".class")) {
            if (in == null) throw new IllegalStateException("Cannot read the class file of " + IMMEDIATE_WINDOW_HANDLER);
            original = in.readAllBytes();
        }
        obtainInstrumentation(lookup).redefineClasses(new ClassDefinition(handler, patch(original)));
        Constants.LOGGER.info("Skipping GraphicsBootstrappers {}", bootstrappers);
    }

    /** {@return the client/server side from {@code --launchTarget}, or empty if there is none} */
    private static Optional<Boolean> isClientLaunch(String[] arguments) {
        var args = Arrays.asList(arguments);
        int index = args.indexOf("--launchTarget");
        if (index < 0 || index + 1 >= args.size()) return Optional.empty();
        return Optional.of(args.get(index + 1).contains("client"));
    }

    private static Optional<Path> jarPath(ResolvedModule module) {
        var location = module.reference().location();
        if (location.isEmpty()) return Optional.empty();
        URI uri = location.get();
        try {
            if ("union".equals(uri.getScheme())) {
                // securejarhandler: union:/path/to/file.jar#<id>!/
                var ssp = uri.getSchemeSpecificPart();
                int hash = ssp.lastIndexOf('#');
                uri = new URI("file", null, hash >= 0 ? ssp.substring(0, hash) : ssp, null);
            }
            var path = Path.of(uri).toAbsolutePath().normalize();
            return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
        } catch (Exception e) {
            Constants.LOGGER.debug("Cannot map module {} at {} to a jar", module.name(), uri);
            return Optional.empty();
        }
    }

    /**
     * Removes the providers of the given modules from the layer's {@code ServicesCatalog}, whose per-service lists
     * are live {@code CopyOnWriteArrayList}s.
     *
     * @return the removed provider class names, by service name
     */
    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> removeServices(MethodHandles.Lookup lookup, ModuleLayer layer, Set<Module> modules) throws Throwable {
        var catalogClass = Class.forName("jdk.internal.module.ServicesCatalog");
        var providerClass = Class.forName("jdk.internal.module.ServicesCatalog$ServiceProvider");
        var catalog = lookup.findVirtual(ModuleLayer.class, "getServicesCatalog", MethodType.methodType(catalogClass)).invoke(layer);
        var map = (Map<String, List<Object>>) lookup.findGetter(catalogClass, "map", Map.class).invoke(catalog);
        MethodHandle moduleOf = lookup.findVirtual(providerClass, "module", MethodType.methodType(Module.class));
        MethodHandle nameOf = lookup.findVirtual(providerClass, "providerName", MethodType.methodType(String.class));

        var removed = new LinkedHashMap<String, List<String>>();
        for (var entry : map.entrySet()) {
            var names = new ArrayList<String>();
            for (var provider : List.copyOf(entry.getValue())) {
                if (modules.contains((Module) moduleOf.invoke(provider)) && entry.getValue().remove(provider)) {
                    names.add((String) nameOf.invoke(provider));
                }
            }
            if (!names.isEmpty()) removed.put(entry.getKey(), names);
        }
        return removed;
    }

    private static MethodHandles.Lookup implLookup() throws ReflectiveOperationException {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        var unsafe = (Unsafe) unsafeField.get(null);
        Field lookupField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        @SuppressWarnings("deprecation")
        var lookup = (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(lookupField), unsafe.staticFieldOffset(lookupField));
        return lookup;
    }

    /**
     * Defines the agent class in the system class loader, then calls {@code InstrumentationImpl.loadAgent} with a
     * manifest-only jar naming it as {@code Launcher-Agent-Class}. Needs neither launch arguments nor jdk.attach.
     */
    private static Instrumentation obtainInstrumentation(MethodHandles.Lookup lookup) throws Throwable {
        var systemLoader = ClassLoader.getSystemClassLoader();
        Class<?> agent;
        try {
            agent = Class.forName(AGENT, false, systemLoader);
        } catch (ClassNotFoundException notDefinedYet) {
            byte[] bytes;
            try (InputStream in = GraphicsBootstrapperGate.class.getResourceAsStream("agent/InstrumentationReceiver.class")) {
                if (in == null) throw new IllegalStateException("Missing " + AGENT);
                bytes = in.readAllBytes();
            }
            agent = (Class<?>) lookup.findVirtual(ClassLoader.class, "defineClass",
                            MethodType.methodType(Class.class, String.class, byte[].class, int.class, int.class))
                    .invoke(systemLoader, AGENT, bytes, 0, bytes.length);
        }

        var jar = Files.createTempFile(Constants.MODID + "-agent", ".jar");
        try {
            var manifest = new Manifest();
            var attributes = manifest.getMainAttributes();
            attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            attributes.putValue("Launcher-Agent-Class", AGENT);
            attributes.putValue("Can-Redefine-Classes", "true");
            try (var ignored = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
                // manifest only
            }
            lookup.findStatic(Class.forName("sun.instrument.InstrumentationImpl"), "loadAgent",
                    MethodType.methodType(void.class, String.class)).invoke(jar.toString());
        } finally {
            Files.deleteIfExists(jar);
        }

        var instrumentation = (Instrumentation) lookup.findStaticGetter(agent, "instrumentation", Instrumentation.class).invoke();
        if (instrumentation == null) throw new IllegalStateException("The agent did not receive an Instrumentation");
        return instrumentation;
    }

    /**
     * Prepends, to every void method that calls {@link GraphicsBootstrapper#bootstrap} and takes a GraphicsBootstrapper
     * parameter (the {@code forEach} lambda in {@code ImmediateWindowHandler.load}, called once per bootstrapper):
     * <pre>{@code if (System.getProperty(SKIP_PROPERTY, "").contains("\n" + bootstrapper.getClass().getName() + "\n")) return;}</pre>
     */
    private static byte[] patch(byte[] classBytes) {
        var node = new ClassNode();
        new ClassReader(classBytes).accept(node, 0);
        int patched = 0;
        for (MethodNode method : node.methods) {
            if (!Type.getReturnType(method.desc).equals(Type.VOID_TYPE) || !callsBootstrap(method)) continue;
            int slot = bootstrapperSlot(method);
            if (slot < 0) continue;

            var proceed = new LabelNode();
            var prefix = new InsnList();
            prefix.add(new LdcInsnNode(SKIP_PROPERTY));
            prefix.add(new LdcInsnNode(""));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false));
            prefix.add(new LdcInsnNode("\n"));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, slot));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false));
            prefix.add(new LdcInsnNode("\n"));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "contains", "(Ljava/lang/CharSequence;)Z", false));
            prefix.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
            prefix.add(new InsnNode(Opcodes.RETURN));
            prefix.add(proceed);
            prefix.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            method.instructions.insert(prefix);
            patched++;
        }
        if (patched == 0) throw new IllegalStateException("No GraphicsBootstrapper call site found in " + IMMEDIATE_WINDOW_HANDLER);

        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean callsBootstrap(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(GRAPHICS_BOOTSTRAPPER) && call.name.equals("bootstrap")) {
                return true;
            }
        }
        return false;
    }

    /** {@return the local variable slot of the GraphicsBootstrapper parameter, or -1} */
    private static int bootstrapperSlot(MethodNode method) {
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        for (Type arg : Type.getArgumentTypes(method.desc)) {
            if (arg.getInternalName().equals(GRAPHICS_BOOTSTRAPPER)) return slot;
            slot += arg.getSize();
        }
        return -1;
    }
}
