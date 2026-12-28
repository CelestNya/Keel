import keel.gameFor

plugins {
    id("keel.minecraft")
    alias(libs.plugins.moddev)
}

val binaryPatches = gameFor(name).binaryPatches

// ModDev exposes the patched game to main compilation only. The hook tests read those class files.
tasks.test { classpath += sourceSets.main.get().compileClasspath }

// ModDev's Mojang repository filter predates the new 26.4 LWJGL modules.
if (binaryPatches) repositories.maven("https://libraries.minecraft.net/") {
    name = "MojangLWJGL"
    content { includeVersionByRegex("org\\.lwjgl", "lwjgl.*", ".*-mojang") }
}

neoForge {
    enable {
        version = project.property("deps.neoforge").toString()
        // 26.4's decompiled HolderSet does not compile with javac. Use the published binary patches.
        if (binaryPatches) isDisableRecompilation = true
    }
}
