package net.meatwo310.sidedmods.bootstrap.agent;

import java.lang.instrument.Instrumentation;

// Defined in the system class loader; must not reference other classes of this mod.
public final class InstrumentationReceiver {
    public static volatile Instrumentation instrumentation;

    private InstrumentationReceiver() {}

    public static void agentmain(String args, Instrumentation inst) {
        instrumentation = inst;
    }
}
