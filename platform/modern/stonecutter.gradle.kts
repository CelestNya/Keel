// Stonecutter controller for the modern (1.20.1+) Minecraft platforms.
plugins {
    id("dev.kikugie.stonecutter")
    alias(libs.plugins.fabric.loom) apply false
}

stonecutter active "1.21.1-fabric"

stonecutter parameters {
    // Enables `//? if fabric {` style conditions in shared sources.
    constants.match(current.project.substringAfterLast('-'), "fabric", "forge", "neoforge")
}
