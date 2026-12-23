plugins {
    id("neoforge-mod-conventions")
}

// Mod Dependencies
dependencies {
}

// The SERVICE layer's catalog orders modules by name hash, so hash 0 makes our GraphicsBootstrapper run first.
val moduleName = "net.meatwo310.sidedmods.lwwtutg"
check(moduleName.hashCode() == 0) { "hashCode of $moduleName must be 0" }

val bootstrapAttributes = mapOf(
    "Automatic-Module-Name" to moduleName,
    // Read by BootstrapperSkipper, which loads this jar as an agent.
    "Launcher-Agent-Class" to "net.meatwo310.sidedmods.bootstrap.agent.InstrumentationReceiver",
    "Can-Redefine-Classes" to "true",
)

tasks.jar {
    manifest {
        attributes(bootstrapAttributes)
    }
}

// Development runs load the mod from a directory, which has no manifest and cannot be loaded as an agent.
val developmentAgentJar = tasks.register<Jar>("developmentAgentJar") {
    description = "Creates a manifest-only agent jar for development runs."
    archiveFileName = "agent.jar"
    destinationDirectory = layout.buildDirectory.dir("developmentAgent")
    manifest {
        attributes(bootstrapAttributes)
    }
}

tasks.named<Sync>("stageModForDevelopment") {
    from(zipTree(developmentAgentJar.flatMap { it.archiveFile }))
}

neoForge.runs.configureEach {
    systemProperty("sidedmods.agentJar", developmentAgentJar.get().archiveFile.get().asFile.absolutePath)
}
