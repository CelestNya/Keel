import keel.gameFor

// Build script applied to every `<minecraft>-fabric` Stonecutter node.
plugins {
    id("keel.minecraft")
}

val minecraft = sc.current.version
val unobfuscated = gameFor(name).unobfuscated
apply(plugin = if (unobfuscated) "net.fabricmc.fabric-loom" else "net.fabricmc.fabric-loom-remap")
val loom = extensions.getByType<net.fabricmc.loom.api.LoomGradleExtensionAPI>()

val fabricLoader = property("deps.fabric_loader").toString()

dependencies {
    add("minecraft", "com.mojang:minecraft:$minecraft")
    if (!unobfuscated) add("mappings", loom.officialMojangMappings())
    add(if (unobfuscated) "implementation" else "modImplementation", "net.fabricmc:fabric-loader:$fabricLoader")
}

loom.runs.configureEach {
    runDirectory = rootProject.layout.projectDirectory.dir(if (unobfuscated) "run/$minecraft" else "run")
}
