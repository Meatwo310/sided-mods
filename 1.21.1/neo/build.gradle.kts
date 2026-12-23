plugins {
    id("neoforge-mod-conventions")
}

// Mod Dependencies
dependencies {
}

// The SERVICE layer's catalog orders modules by name hash, so hash 0 makes our GraphicsBootstrapper run first.
val moduleName = "net.meatwo310.sidedmods.lwwtutg"
check(moduleName.hashCode() == 0) { "hashCode of $moduleName must be 0" }

tasks.jar {
    manifest {
        attributes(
            "Automatic-Module-Name" to moduleName,
            // Read by BootstrapperSkipper, which loads this jar as an agent.
            "Launcher-Agent-Class" to "net.meatwo310.sidedmods.bootstrap.agent.InstrumentationReceiver",
            "Can-Redefine-Classes" to "true",
        )
    }
}
