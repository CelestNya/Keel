import keel.gameFor
import keel.verifyModJar

// Shared packaging for Stonecutter projects named <minecraft>-<loader>.
plugins {
    java
}

val target = project.name
val loader = target.substringAfterLast('-')
val game = gameFor(target)
val trackingOrder = game.controller == "modern" && !game.api.chunkBatches
val platform = game.platform(loader)
val loaderSources = project.parent!!.layout.projectDirectory.dir("src/$platform")
val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val javaVersion = game.java
val netty40 = game.netty40

group = property("mod.group").toString()
version = "$modVersion+$target"
base.archivesName = modId

// Stonecutter supplies src/main. Only add the selected loader's entrypoint and resources.
sourceSets.main {
    java.srcDir(loaderSources.dir("java"))
    if (game.api.packetTypes) java.exclude("**/LegacyPacketNames.java")
    if (trackingOrder) {
        java.exclude("**/PlayerChunkSenderMixin.java", "**/ChunkMapMixin.java")
        java.srcDir(project.parent!!.layout.projectDirectory.dir("src/${game.minecraft}/java"))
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

val metadata = mutableMapOf(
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
    "fabricLoginMixin" to if (game.loginOptions) "" else "\"FabricLoginMixin\"",
    "chunkMixins" to if (trackingOrder) "\"TrackingOrderMixin\"" else "\"ChunkMapMixin\", \"PlayerChunkSenderMixin\"",
)

game.fml?.let { metadata["fml"] = it }
game.packFormat?.let { metadata["packFormat"] = it }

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

if (game.controller == "modern") {
    val libs = versionCatalogs.named("libs")
    dependencies {
        testImplementation(platform(libs.findLibrary("junit-bom").get()))
        testImplementation(libs.findLibrary("junit-jupiter").get())
        testImplementation(libs.findLibrary("asm-tree").get())
        testRuntimeOnly(libs.findLibrary("junit-launcher").get())
    }
    tasks.test { useJUnitPlatform() }
}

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

// Loom and SRG remapping can change the final archive after the jar task.
val verifyArchive = tasks.register("verifyModJar") {
    group = "verification"
    description = "Checks the Minecraft requirement and mixins in the production mod JAR."
    dependsOn(tasks.assemble)
    val archive = layout.buildDirectory.file("libs/$modId-${project.version}.jar")
    inputs.file(archive)
    doLast { verifyModJar(archive.get().asFile, game, loader) }
}
tasks.check { dependsOn(verifyArchive) }
