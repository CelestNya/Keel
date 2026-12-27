plugins {
    id("keel.minecraft")
    alias(libs.plugins.moddev)
}

// ModDev's Mojang repository filter predates the new 26.4 LWJGL modules.
if (sc.current.parsed >= "26.4") repositories.maven("https://libraries.minecraft.net/") {
    name = "MojangLWJGL"
    content { includeVersionByRegex("org\\.lwjgl", "lwjgl.*", ".*-mojang") }
}

neoForge {
    enable {
        version = project.property("deps.neoforge").toString()
        // 26.4's decompiled HolderSet does not compile with javac. Use the published binary patches.
        if (sc.current.parsed >= "26.4") isDisableRecompilation = true
    }
}
