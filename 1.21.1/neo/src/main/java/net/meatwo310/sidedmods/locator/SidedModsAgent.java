package net.meatwo310.sidedmods.locator;

import net.meatwo310.sidedmods.Constants;
import net.meatwo310.sidedmods.ModSelector;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;

/**
 * Optional Java agent ({@code -javaagent:<this jar>}) that keeps excluded jars out of FML's service layer.
 * <p>
 * Jars providing FML services (for example Sodium's {@code GraphicsBootstrapper}) are loaded by
 * {@code ModDirTransformerDiscoverer} before any mod locator runs, so {@link SidedModsLocator} cannot skip them.
 * Before FML starts, this agent works out which jars in the mods folder are excluded on this side and patches
 * {@code ModDirTransformerDiscoverer.shouldLoadInServiceLayer(Path)} to return {@code false} for them. They then
 * reach normal mod discovery as plain jars, where {@link SidedModsLocator} skips them.
 * <p>
 * The agent never fails the launch: on any problem it prints a warning and leaves FML untouched. It must not use
 * logging or FML classes, which are not set up yet.
 */
public final class SidedModsAgent {
    /** System property holding the {@code Set<String>} of excluded jar file names, read by the patched method. */
    private static final String EXCLUDED_PROPERTY = "sidedmods.agent.excluded";
    private static final String PATCHED_PROPERTY = "sidedmods.agent.patched";

    private static final String TARGET_CLASS = "net/neoforged/fml/loading/ModDirTransformerDiscoverer";
    private static final String TARGET_METHOD = "shouldLoadInServiceLayer";
    private static final String TARGET_DESC = "(Ljava/nio/file/Path;)Z";

    private SidedModsAgent() {}

    public static void premain(String agentArgs, Instrumentation instrumentation) {
        try {
            exposeNightConfig(instrumentation);
            run(instrumentation);
        } catch (Throwable t) {
            log("Disabled because of an unexpected error; FML is left untouched");
            t.printStackTrace();
        }
    }

    private static void run(Instrumentation instrumentation) throws Exception {
        var command = System.getProperty("sun.java.command", "");
        var launchTarget = argument(command, "--launchTarget");
        if (launchTarget == null) {
            log("Could not find --launchTarget in the launch command; doing nothing");
            return;
        }

        boolean server;
        if (launchTarget.contains("server")) {
            server = true;
        } else if (launchTarget.contains("client")) {
            server = false;
        } else {
            log("Unsupported launch target " + launchTarget + "; doing nothing");
            return;
        }

        var gameDirArg = argument(command, "--gameDir");
        var gameDir = Path.of(gameDirArg != null ? gameDirArg : System.getProperty("user.dir")).toAbsolutePath().normalize();
        var config = SidedModsConfig.load(gameDir.resolve("config"));
        ModSelector excluded = server ? config.clientOnly() : config.serverOnly();
        var excludedKey = server ? SidedModsConfig.CLIENT_ONLY : SidedModsConfig.SERVER_ONLY;
        if (excluded.isEmpty()) {
            log("No " + excludedKey + " mods configured; doing nothing");
            return;
        }

        var fileNames = new HashSet<String>();
        for (var jar : ModJars.list(gameDir.resolve("mods"))) {
            List<String> modIds;
            try {
                modIds = ModJars.readModIds(jar);
            } catch (Exception e) {
                modIds = List.of();
            }
            var fileName = jar.getFileName().toString();
            if (excluded.match(fileName, modIds).isPresent()) fileNames.add(fileName);
        }
        if (fileNames.isEmpty()) {
            log("No jar matches " + excludedKey + "; doing nothing");
            return;
        }

        System.getProperties().put(EXCLUDED_PROPERTY, Set.copyOf(fileNames));
        instrumentation.addTransformer(new Transformer());
        log("Keeping " + fileNames.size() + " " + excludedKey + " jar(s) out of the FML service layer ("
                + (server ? "dedicated server" : "client") + ", launch target " + launchTarget + ")");
    }

    /**
     * NeoForge's launcher passes most libraries through the {@code legacyClassPath} property instead of the class path,
     * so NightConfig (needed to read the config and mods.toml files) is not visible to this agent. Append its jars to
     * the system class loader. ASM is on the module path and visible already.
     */
    private static void exposeNightConfig(Instrumentation instrumentation) throws Exception {
        try {
            Class.forName("com.electronwill.nightconfig.toml.TomlParser", false, ClassLoader.getSystemClassLoader());
            return;
        } catch (ClassNotFoundException ignored) {
        }

        var legacyClassPath = System.getProperty("legacyClassPath");
        if (legacyClassPath == null) return;
        for (var entry : legacyClassPath.split(File.pathSeparator)) {
            var path = Path.of(entry);
            if (path.toString().replace('\\', '/').contains("/com/electronwill/night-config/") && Files.isRegularFile(path)) {
                instrumentation.appendToSystemClassLoaderSearch(new JarFile(path.toFile()));
            }
        }
    }

    /**
     * Returns the value following {@code name} in the launch command. The value ends at the next {@code " --"}, so
     * paths containing spaces survive.
     */
    private static String argument(String command, String name) {
        var key = " " + name + " ";
        var start = command.indexOf(key);
        if (start < 0) return null;
        start += key.length();
        var end = command.indexOf(" --", start);
        var value = (end < 0 ? command.substring(start) : command.substring(start, end)).trim();
        if (!name.equals("--gameDir")) {
            // Single-token values: stop at the first space (e.g. trailing "nogui").
            var space = value.indexOf(' ');
            if (space >= 0) value = value.substring(0, space);
        }
        return value.isEmpty() ? null : value;
    }

    private static void log(String message) {
        System.out.println("[" + Constants.MODID + " agent] " + message);
    }

    private static final class Transformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (!TARGET_CLASS.equals(className)) return null;
            try {
                var reader = new ClassReader(classfileBuffer);
                var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                var patched = new boolean[1];
                reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                        var mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                        if ((access & Opcodes.ACC_STATIC) == 0 || !TARGET_METHOD.equals(name) || !TARGET_DESC.equals(descriptor)) {
                            return mv;
                        }
                        patched[0] = true;
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                injectExclusionCheck(mv);
                            }
                        };
                    }
                }, 0);

                if (!patched[0]) {
                    log("Could not find " + TARGET_METHOD + TARGET_DESC + " in " + className
                            + "; this FML version is not supported, service jars will not be skipped");
                    return null;
                }
                System.setProperty(PATCHED_PROPERTY, "true");
                log("Patched " + className.replace('/', '.') + "." + TARGET_METHOD);
                return writer.toByteArray();
            } catch (Throwable t) {
                log("Failed to patch " + className + "; FML is left untouched");
                t.printStackTrace();
                return null;
            }
        }

        /**
         * Injects, using only {@code java.base} classes (the FML class loader cannot see this agent):
         * <pre>{@code
         * if (System.getProperties().get(EXCLUDED_PROPERTY) instanceof Set<?> s
         *         && s.contains(path.getFileName().toString())) return false;
         * }</pre>
         */
        private static void injectExclusionCheck(MethodVisitor mv) {
            var notASet = new Label();
            var proceed = new Label();
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false);
            mv.visitLdcInsn(EXCLUDED_PROPERTY);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
            mv.visitInsn(Opcodes.DUP);
            mv.visitTypeInsn(Opcodes.INSTANCEOF, "java/util/Set");
            mv.visitJumpInsn(Opcodes.IFEQ, notASet);
            mv.visitTypeInsn(Opcodes.CHECKCAST, "java/util/Set");
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/nio/file/Path", "getFileName", "()Ljava/nio/file/Path;", true);
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/nio/file/Path", "toString", "()Ljava/lang/String;", true);
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/Set", "contains", "(Ljava/lang/Object;)Z", true);
            mv.visitJumpInsn(Opcodes.IFEQ, proceed);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitInsn(Opcodes.IRETURN);
            mv.visitLabel(notASet);
            mv.visitFrame(Opcodes.F_SAME1, 0, null, 1, new Object[]{"java/lang/Object"});
            mv.visitInsn(Opcodes.POP);
            mv.visitLabel(proceed);
            mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        }
    }
}
