// Shared packaging for Stonecutter projects named <minecraft>-<loader>.
plugins {
    java
}

val target = project.name
val loader = target.substringAfterLast('-')
val legacy = target.startsWith("1.20.1-")
val platform = if (legacy && loader == "neoforge") "forge" else loader
val loaderSources = project.parent!!.layout.projectDirectory.dir("src/$platform")
val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val javaVersion = property("deps.java").toString().toInt()
val netty40 = target == "1.7.10-forge"

group = property("mod.group").toString()
version = "$modVersion+$target"
base.archivesName = modId

// Stonecutter supplies src/main. Only add the selected loader's entrypoint and resources.
sourceSets.main {
    java.srcDir(loaderSources.dir("java"))
    if (legacy) {
        java.exclude("**/PlayerChunkSenderMixin.java", "**/ChunkMapMixin.java")
        java.srcDir(project.parent!!.layout.projectDirectory.dir("src/1.20.1/java"))
    }
    resources.srcDir(loaderSources.dir("resources"))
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

val metadata = mapOf(
    "id" to modId,
    "name" to property("mod.name"),
    "author" to property("mod.author"),
    "version" to version.toString(),
    "modVersion" to modVersion,
    "description" to property("mod.description"),
    "license" to property("mod.license"),
    "sources" to property("mod.sources"),
    "minecraft" to property("deps.minecraft_range"),
    "loader" to property("deps.loader_range"),
    "java" to javaVersion,
    "fml" to if (legacy) 47 else 52,
    "packFormat" to if (legacy) 15 else 34,
    "chunkMixins" to if (legacy) "\"TrackingOrderMixin\"" else "\"ChunkMapMixin\", \"PlayerChunkSenderMixin\"",
)

tasks.processResources {
    from(rootProject.tasks.named("generateModIcon")) { into("assets/$modId") }
    if (loader == "fabric") from(rootProject.tasks.named("generateHudLabels")) { into("dev/keel/hud") }
    inputs.properties(metadata)
    filesMatching(listOf("fabric.mod.json", "mcmod.info", "META-INF/neoforge.mods.toml", "META-INF/mods.toml", "pack.mcmeta", "*.mixins.json")) {
        expand(metadata)
    }
}

// Only Keel's own modules belong in the mod jar. Minecraft provides Netty.
val bundled = configurations.register("bundled") { isTransitive = false }

dependencies {
    if (netty40) {
        implementation(project(":java:core"))
        implementation(project(path = ":java:netty", configuration = "netty40Elements"))
        bundled(project(path = ":java:netty", configuration = "netty40Elements"))
    } else {
        implementation(project(":java:netty"))
        bundled(project(":java:netty"))
    }
    bundled(project(path = ":java:core", configuration = "shadowRuntimeElements"))
}

tasks.jar {
    from(bundled.flatMap { it.elements }.map { files -> files.map { zipTree(it) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
    from(rootProject.file("LICENSE")) { rename { "LICENSE_$modId" } }
    from(rootProject.file("NOTICE")) { rename { "NOTICE_$modId" } }
}
