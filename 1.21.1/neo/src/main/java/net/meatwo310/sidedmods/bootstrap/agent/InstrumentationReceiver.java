package net.meatwo310.sidedmods.bootstrap.agent;

import java.lang.instrument.Instrumentation;

/**
 * Java agent entry point. {@code GraphicsBootstrapperGate} defines a copy of this class in the system class loader
 * and loads it as an agent; the JVM then hands over its {@link Instrumentation}. Must not reference other classes
 * of this mod, which the system class loader cannot see.
 */
public final class InstrumentationReceiver {
    public static volatile Instrumentation instrumentation;

    private InstrumentationReceiver() {}

    public static void agentmain(String args, Instrumentation inst) {
        instrumentation = inst;
    }
}
