import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import keel.gameFor

// Forge through 49 uses SRG members. NeoForge after 47 and Forge 50+ use Mojang names.
plugins {
    id("keel.minecraft")
    alias(libs.plugins.shadow) apply false
}

val minecraft = sc.current.version
val gameVersion = gameFor(name)
val fork = project.name.endsWith("-neoforge")
val neo = fork && gameVersion.platform("neoforge") == "neoforge"
val forgeMajor = if (neo) null else requireNotNull(gameVersion.fml)
val shadeExtras = gameVersion.shadeExtras
val bundleExtras = forgeMajor != null && forgeMajor < 60
val mappingsVersion = gameVersion.mcp.takeUnless { neo }
val srg = mappingsVersion != null
val unobfuscated = gameVersion.unobfuscated
apply(plugin = if (unobfuscated) "net.fabricmc.fabric-loom" else "net.fabricmc.fabric-loom-remap")
val loom = extensions.getByType<net.fabricmc.loom.api.LoomGradleExtensionAPI>()

repositories {
    mavenCentral()
    maven("https://maven.minecraftforge.net/") {
        content { includeGroup("net.minecraftforge"); includeGroup("de.oceanlabs.mcp"); includeGroup("org.spongepowered") }
        metadataSources { artifact() }
    }
    if (gameVersion.payloadRegistry("neoforge") && fork) maven("https://maven.neoforged.net/releases/") {
        content { includeModule("net.neoforged", "bus") }
    }
    if (fork) maven("https://maven.neoforged.net/releases/") {
        content { includeGroup("net.neoforged.fancymodloader"); includeGroup("net.neoforged") }
        // Earlier NeoForge releases publish a POM and a universal classifier without a plain JAR.
        metadataSources { mavenPom(); ignoreGradleMetadataRedirection(); artifact() }
    }
}

val extras = configurations.create("extras") { isTransitive = false }
val mcp = configurations.create("mcp") { isTransitive = false }
val tools = configurations.create("tools")
dependencies {
    add("minecraft", "com.mojang:minecraft:$minecraft")
    if (!unobfuscated) add("mappings", loom.officialMojangMappings())
    if (fork) {
        val fml = property("deps.fml").toString()
        if (!neo || fml.startsWith("1.")) compileOnly("net.neoforged.fancymodloader:language-java:$fml@jar")
        compileOnly("net.neoforged.fancymodloader:loader:$fml@jar")
        if (neo) {
            compileOnly("net.neoforged:neoforge:${property("deps.neoforge")}:universal@jar")
            if (gameVersion.payloadRegistry("neoforge")) compileOnly("net.neoforged:bus:8.0.5@jar")
            // The @Mod annotation references Dist from the loader's merge tool API.
            compileOnly("net.neoforged:mergetool:2.0.0:api@jar")
        }
    } else {
        val forge = property("deps.forge")
        compileOnly("net.minecraftforge:javafmllanguage:$forge@jar")
        compileOnly("net.minecraftforge:fmlloader:$forge@jar")
    }
    // Match the annotation descriptors supplied by the loader, including Fabric's Mixin fork on NeoForge.
    val mixin = when {
        forgeMajor == null -> property("deps.mixin")
        forgeMajor == 37 -> "org.spongepowered:mixin:0.8.4"
        forgeMajor <= 50 -> "org.spongepowered:mixin:0.8.5"
        else -> "org.spongepowered:mixin:0.8.7"
    }
    compileOnly("$mixin@jar")
    // Loom adds EnvType annotations to the merged compile jar. Never package the loader.
    compileOnly("net.fabricmc:fabric-loader:0.17.3@jar")
    compileOnly("io.github.llamalad7:mixinextras-common:0.5.0") { isTransitive = false }
    compileOnly(libs.asm.tree)
    if (shadeExtras) extras("io.github.llamalad7:mixinextras-common:0.5.0")
    else if (bundleExtras) extras("io.github.llamalad7:mixinextras-forge:0.5.0")
    if (srg) {
        mcp("de.oceanlabs.mcp:mcp_config:$mappingsVersion@zip")
        tools("net.fabricmc:tiny-remapper:0.15.0")
        tools("net.fabricmc:mapping-io:0.8.0")
    }
}

// Loom provides the mapped vanilla compile classpath only. Fabric intermediary
// names must never be written to a Forge distribution.
if (!unobfuscated) tasks.named("remapJar") { enabled = false }
tasks.jar {
    if (!neo) {
        manifest.attributes("MixinConfigs" to "keel.mixins.json")
        if (bundleExtras && !shadeExtras) from(extras) { into("META-INF/jarjar") }
        else exclude("META-INF/jarjar/**")
    }
    if (!srg) {
        archiveClassifier.set("")
        destinationDirectory.set(layout.buildDirectory.dir("libs"))
    }
}
if (srg) {
    val destination = if (shadeExtras) "remapped" else "libs"
    val output = layout.buildDirectory.file("$destination/keel-${project.version}.jar")
    val remapForge = tasks.register<JavaExec>("remapForge") {
        val tool = rootProject.file("build-logic/tools/RemapForge.java")
        val input = tasks.jar.flatMap { it.archiveFile }
        val mappings = providers.provider { loom.mappingsFile }
        val game = providers.provider { loom.namedMinecraftJars.singleFile }
        inputs.files(tool, input, mcp, mappings, game).withPathSensitivity(PathSensitivity.NONE)
        outputs.file(output)
        classpath = tools
        mainClass.set(tool.absolutePath)
        doFirst {
            args(input.get().asFile, output.get().asFile, mappings.get(), mcp.singleFile, game.get())
        }
    }
    // Forge 37–39 and 41 lack JarJar. Relocate after SRG remapping so the
    // remapper can still recognize the original injector annotations.
    val distribution = if (shadeExtras) tasks.register<ShadowJar>("shadeExtras") {
        dependsOn(remapForge)
        archiveClassifier.set("")
        destinationDirectory.set(layout.buildDirectory.dir("libs"))
        manifest.attributes("MixinConfigs" to "keel.mixins.json")
        from(output.map { zipTree(it) })
        from(extras.elements.map { files -> files.map { zipTree(it) } })
        exclude("META-INF/MANIFEST.MF", "META-INF/services/javax.annotation.processing.Processor")
        relocate("com.llamalad7.mixinextras", "dev.keel.internal.mixinextras")
    } else remapForge
    tasks.assemble { dependsOn(distribution) }
}
