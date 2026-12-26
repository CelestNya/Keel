plugins {
    id("keel.minecraft")
    alias(libs.plugins.moddev)
}

neoForge {
    version = property("deps.neoforge").toString()
}
