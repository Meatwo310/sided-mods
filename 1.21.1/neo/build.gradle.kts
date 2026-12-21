plugins {
    id("neoforge-mod-conventions")
}

// Mod Dependencies
dependencies {
}

// This jar provides FML services and is loaded into the SERVICE module layer, so give it a stable module name
// instead of one derived from the file name. The random-looking suffix makes String.hashCode() of the name 0,
// which puts this module first in the layer's service catalog so its GraphicsBootstrapper runs before all others
// (see GraphicsBootstrapperGate). Keep the hash at 0 if you change it.
tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "net.meatwo310.sidedmods.lwwtutg")
    }
}
