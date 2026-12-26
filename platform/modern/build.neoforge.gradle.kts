plugins {
    id("keel.minecraft")
    alias(libs.plugins.moddev)
}

neoForge {
    enable {
        version = project.property("deps.neoforge").toString()
        // 26.4's decompiled HolderSet does not compile with javac. Use the published binary patches.
        if (sc.current.parsed >= "26.4") isDisableRecompilation = true
    }
}
