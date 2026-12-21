package net.meatwo310.sidedmods.bootstrap;

import net.meatwo310.sidedmods.Constants;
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

import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

final class BootstrapperSkipper {
    private static final String SKIP_PROPERTY = "sidedmods.skippedGraphicsBootstrappers";
    private static final String DELIMITER = "\n";
    private static final String IMMEDIATE_WINDOW_HANDLER = "net.neoforged.fml.loading.ImmediateWindowHandler";
    private static final String AGENT = "net.meatwo310.sidedmods.bootstrap.agent.InstrumentationReceiver";
    private static final String GRAPHICS_BOOTSTRAPPER = Type.getInternalName(GraphicsBootstrapper.class);

    private BootstrapperSkipper() {}

    static void skip(Collection<String> bootstrappers) throws Throwable {
        if (bootstrappers.isEmpty()) return;
        System.setProperty(SKIP_PROPERTY, DELIMITER + String.join(DELIMITER, bootstrappers) + DELIMITER);
        Class<?> handler = Class.forName(IMMEDIATE_WINDOW_HANDLER, false, GraphicsBootstrapper.class.getClassLoader());
        byte[] original;
        try (InputStream in = handler.getResourceAsStream(handler.getSimpleName() + ".class")) {
            if (in == null) throw new IllegalStateException("Cannot read the class file of " + IMMEDIATE_WINDOW_HANDLER);
            original = in.readAllBytes();
        }
        MethodHandles.Lookup lookup = ServicesCatalogAccess.implLookup();
        obtainInstrumentation(lookup).redefineClasses(new ClassDefinition(handler, patch(original)));
    }

    static void clearPending() {
        System.clearProperty(SKIP_PROPERTY);
    }

    // loadAgent needs neither launch arguments nor jdk.attach; the receiver is defined in the system loader because the agent jar is manifest-only.
    private static Instrumentation obtainInstrumentation(MethodHandles.Lookup lookup) throws Throwable {
        ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        Class<?> agent;
        try {
            agent = Class.forName(AGENT, false, systemLoader);
        } catch (ClassNotFoundException notDefinedYet) {
            byte[] bytes;
            try (InputStream in = BootstrapperSkipper.class.getResourceAsStream("agent/InstrumentationReceiver.class")) {
                if (in == null) throw new IllegalStateException("Missing " + AGENT);
                bytes = in.readAllBytes();
            }
            agent = (Class<?>) lookup.findVirtual(ClassLoader.class, "defineClass",
                            MethodType.methodType(Class.class, String.class, byte[].class, int.class, int.class))
                    .invoke(systemLoader, AGENT, bytes, 0, bytes.length);
        }

        Path jar = Files.createTempFile(Constants.MODID + "-agent", ".jar");
        try {
            Manifest manifest = new Manifest();
            Attributes attributes = manifest.getMainAttributes();
            attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            attributes.putValue("Launcher-Agent-Class", AGENT);
            attributes.putValue("Can-Redefine-Classes", "true");
            try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
                // manifest only
            }
            lookup.findStatic(Class.forName("sun.instrument.InstrumentationImpl"), "loadAgent",
                    MethodType.methodType(void.class, String.class)).invoke(jar.toString());
        } finally {
            Files.deleteIfExists(jar);
        }

        Instrumentation instrumentation = (Instrumentation) lookup.findStaticGetter(agent, "instrumentation", Instrumentation.class).invoke();
        if (instrumentation == null) throw new IllegalStateException("The agent did not receive an Instrumentation");
        return instrumentation;
    }

    // Prepends `if (System.getProperty(SKIP_PROPERTY, "").contains("\n" + bootstrapper.getClass().getName() + "\n")) return;`
    private static byte[] patch(byte[] classBytes) {
        ClassNode node = new ClassNode();
        new ClassReader(classBytes).accept(node, 0);
        int patched = 0;
        for (MethodNode method : node.methods) {
            if (!Type.getReturnType(method.desc).equals(Type.VOID_TYPE) || !callsBootstrap(method)) continue;
            int slot = bootstrapperSlot(method);
            if (slot < 0) continue;

            LabelNode proceed = new LabelNode();
            InsnList prefix = new InsnList();
            prefix.add(new LdcInsnNode(SKIP_PROPERTY));
            prefix.add(new LdcInsnNode(""));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false));
            prefix.add(new LdcInsnNode(DELIMITER));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, slot));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false));
            prefix.add(new LdcInsnNode(DELIMITER));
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

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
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
