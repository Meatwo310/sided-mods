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

// FML 4.x runs GraphicsBootstrappers before its side check; this one runs first (see build.gradle.kts).
public class GraphicsBootstrapperGate implements GraphicsBootstrapper {
    private static final String SKIP_PROPERTY = "sidedmods.skippedGraphicsBootstrappers";
    private static final String IMMEDIATE_WINDOW_HANDLER = "net.neoforged.fml.loading.ImmediateWindowHandler";
    private static final String AGENT = "net.meatwo310.sidedmods.bootstrap.agent.InstrumentationReceiver";
    private static final String GRAPHICS_BOOTSTRAPPER = Type.getInternalName(GraphicsBootstrapper.class);

    private static volatile Set<Path> excludedServiceJars = Set.of();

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
            Constants.LOGGER.error("Failed to load config/{}", SidedModsConfig.FILE_NAME, e);
            return;
        }
        var excluded = client.get() ? config.serverOnlyServiceJars() : config.clientOnlyServiceJars();
        var excludedKey = client.get() ? SidedModsConfig.SERVER_ONLY_SERVICE_JARS : SidedModsConfig.CLIENT_ONLY_SERVICE_JARS;
        var plain = client.get() ? config.serverOnly() : config.clientOnly();
        var plainKey = client.get() ? SidedModsConfig.SERVER_ONLY : SidedModsConfig.CLIENT_ONLY;
        if (excluded.isEmpty() && plain.isEmpty()) return;

        try {
            exclude(excluded, excludedKey, plain, plainKey);
        } catch (Throwable t) {
            System.clearProperty(SKIP_PROPERTY);
            Constants.LOGGER.error("Failed to exclude service jars", t);
        }
    }

    private void exclude(ModSelector excluded, String excludedKey, ModSelector plain, String plainKey) throws Throwable {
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
                // Already loaded into the SERVICE layer, so the plain lists cannot skip it.
                plain.match(fileName, modIds).ifPresent(entry -> Constants.LOGGER.warn(
                        "{} is a service jar and cannot be skipped by {}; consider listing \"{}\" in {} instead", fileName, plainKey, entry, excludedKey));
                continue;
            }
            Constants.LOGGER.info("Excluding service jar {} ({} \"{}\")", fileName, excludedKey, match.get());
            targets.put(module, jar.get());
        }
        if (targets.isEmpty()) return;

        var lookup = implLookup();
        var removed = removeServices(lookup, layer, targets.keySet());
        excludedServiceJars = Set.copyOf(targets.values());
        Constants.LOGGER.info("Removed services: {}", removed);

        // The running loop iterates over a snapshot, so removing them from the catalog is not enough.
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

    // The per-service lists are live CopyOnWriteArrayLists.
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

    // Prepends `if (System.getProperty(SKIP_PROPERTY, "").contains("\n" + bootstrapper.getClass().getName() + "\n")) return;`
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

    private static int bootstrapperSlot(MethodNode method) {
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        for (Type arg : Type.getArgumentTypes(method.desc)) {
            if (arg.getInternalName().equals(GRAPHICS_BOOTSTRAPPER)) return slot;
            slot += arg.getSize();
        }
        return -1;
    }
}
