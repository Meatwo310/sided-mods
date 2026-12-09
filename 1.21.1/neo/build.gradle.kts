plugins {
    id("neoforge-mod-conventions")
}

// Mod Dependencies
dependencies {
}

// This jar only provides an FML locator service and is loaded into the SERVICE module layer,
// so give it a stable module name instead of one derived from the file name.
tasks.jar {
    manifest {
        attributes(
            "Automatic-Module-Name" to "net.meatwo310.sidedmods",
            // Optional -javaagent entry point that also keeps excluded FML service jars out of the service layer.
            "Premain-Class" to "net.meatwo310.sidedmods.locator.SidedModsAgent",
        )
    }
}
