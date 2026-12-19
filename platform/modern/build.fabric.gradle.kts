// Build script applied to every `<minecraft>-fabric` Stonecutter node.
plugins {
    id("net.fabricmc.fabric-loom-remap")
}

val minecraft = sc.current.version
val javaVersion = when {
    sc.current.parsed >= "1.20.5" -> 21
    sc.current.parsed >= "1.18" -> 17
    sc.current.parsed >= "1.17" -> 16
    else -> 8
}

fun prop(name: String) = property(name).toString()

val modId = prop("mod.id")
group = prop("mod.group")
version = "${prop("mod.version")}+$minecraft-fabric"
base.archivesName = modId

// Loader-independent modules are shaded into the mod jar (their packages are unique).
val bundled = configurations.register("bundled") { isTransitive = false }

dependencies {
    minecraft("com.mojang:minecraft:$minecraft")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:${prop("deps.fabric_loader")}")

    implementation(project(":java:netty"))
    bundled(project(":java:core"))
    bundled(project(":java:netty"))
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(maxOf(javaVersion, 21))
    sourceCompatibility = JavaVersion.toVersion(javaVersion)
    targetCompatibility = JavaVersion.toVersion(javaVersion)
}

tasks.withType<JavaCompile>().configureEach {
    options.release = javaVersion
    options.encoding = "UTF-8"
}

loom {
    runs.configureEach {
        runDirectory = rootProject.layout.projectDirectory.dir("run")
    }
}

tasks.processResources {
    val properties = mapOf(
        "id" to modId,
        "name" to prop("mod.name"),
        "version" to version.toString(),
        "description" to prop("mod.description"),
        "license" to prop("mod.license"),
        "sources" to prop("mod.sources"),
        "minecraft" to prop("deps.minecraft_range"),
        "java" to javaVersion,
    )
    inputs.properties(properties)
    filesMatching(listOf("fabric.mod.json", "*.mixins.json")) { expand(properties) }
    // Loader-specific descriptors of other platforms must not leak into this jar.
    exclude("META-INF/neoforge.mods.toml", "META-INF/mods.toml")
}

tasks.jar {
    from(bundled.flatMap { it.elements }.map { files -> files.map { zipTree(it) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
    from(rootProject.file("LICENSE")) { rename { "LICENSE_$modId" } }
}
