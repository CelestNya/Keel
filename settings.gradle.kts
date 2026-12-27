pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForge" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie" }
    }
    includeBuild("build-logic")
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("dev.kikugie.stonecutter") version "0.10.1"
}

rootProject.name = "keel"

include(":native", ":java:core", ":java:netty")

// Minecraft-facing code: one Stonecutter node per "<minecraft>-<loader>" pair.
include(":platform:modern", ":platform:legacy")
stonecutter {
    create(":platform:legacy") {
        for (mc in listOf("1.7.10", "1.12.1", "1.12.2", "1.16.5")) {
            version("$mc-forge", mc)
        }
        version("1.16.5-fabric", "1.16.5")
        vcsVersion = "1.16.5-forge"
    }
    create(":platform:modern") {
        fun target(minecraft: String, vararg loaders: String) = loaders.forEach {
            // NeoForge 47 still uses Forge's package names, metadata and SRG mappings.
            val platform = if (minecraft == "1.20.1" && it == "neoforge") "forge" else it
            version("$minecraft-$it", minecraft).buildscript = "build.$platform.gradle.kts"
        }
        target("1.20.1", "fabric", "forge", "neoforge")
        target("1.21.1", "fabric", "forge", "neoforge")
        target("26.2", "fabric")
        target("26.3", "fabric")
        target("26.4", "fabric", "neoforge")
        vcsVersion = "1.21.1-fabric"
    }
}
