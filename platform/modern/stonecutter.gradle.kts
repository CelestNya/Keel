import keel.gameFor

// Stonecutter controller for the modern (1.20.1+) Minecraft platforms.
plugins {
    id("dev.kikugie.stonecutter")
    id("keel.minecraft") apply false
    alias(libs.plugins.fabric.loom) apply false
}

stonecutter active "1.21.1-fabric"

stonecutter parameters {
    // Enables `//? if fabric {` style conditions in shared sources.
    val loader = current.project.substringAfterLast('-')
    constants.putAll(gameFor(current.project).constants(loader))
    constants.match(loader, "fabric", "forge", "neoforge")
}
