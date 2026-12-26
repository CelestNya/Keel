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
include(":platform:modern")
stonecutter {
    create(":platform:modern") {
        fun target(minecraft: String, vararg loaders: String) = loaders.forEach {
            version("$minecraft-$it", minecraft).buildscript = "build.$it.gradle.kts"
        }
        target("1.21.1", "fabric", "neoforge")
        target("26.3", "fabric")
        vcsVersion = "1.21.1-fabric"
    }
}
