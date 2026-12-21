plugins {
    id("neoforge-mod-conventions")
}

// Mod Dependencies
dependencies {
}

// hashCode() of this name is 0, so this jar's GraphicsBootstrapper runs first. Keep it that way.
tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "net.meatwo310.sidedmods.lwwtutg")
    }
}
