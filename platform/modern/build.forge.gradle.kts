import keel.gameFor

// Forge 52 uses Mojang names. Both 47.x loaders use Mojang classes with SRG members.
plugins {
    id("keel.minecraft")
}

val minecraft = sc.current.version
val mappingsVersion = gameFor(name).mcp
val srg = mappingsVersion != null
val fork = project.name.endsWith("-neoforge")
apply(plugin = "net.fabricmc.fabric-loom-remap")
val loom = extensions.getByType<net.fabricmc.loom.api.LoomGradleExtensionAPI>()

repositories {
    mavenCentral()
    maven("https://maven.minecraftforge.net/") {
        content { includeGroup("net.minecraftforge"); includeGroup("de.oceanlabs.mcp"); includeGroup("org.spongepowered") }
        metadataSources { artifact() }
    }
    if (fork) maven("https://maven.neoforged.net/releases/") {
        content { includeGroup("net.neoforged.fancymodloader") }
        metadataSources { artifact() }
    }
}

val extras = configurations.create("extras") { isTransitive = false }
val mcp = configurations.create("mcp") { isTransitive = false }
val tools = configurations.create("tools")
dependencies {
    add("minecraft", "com.mojang:minecraft:$minecraft")
    add("mappings", loom.officialMojangMappings())
    if (fork) {
        val fml = property("deps.fml")
        compileOnly("net.neoforged.fancymodloader:language-java:$fml@jar")
        compileOnly("net.neoforged.fancymodloader:loader:$fml@jar")
    } else {
        val forge = property("deps.forge")
        compileOnly("net.minecraftforge:javafmllanguage:$forge@jar")
        compileOnly("net.minecraftforge:fmlloader:$forge@jar")
    }
    // Forge's @Redirect and @ModifyArg take one @At, unlike Fabric's array-valued annotations.
    compileOnly("org.spongepowered:mixin:${if (srg) "0.8.5" else "0.8.7"}@jar")
    // Loom adds EnvType annotations to the merged compile jar. Never package the loader.
    compileOnly("net.fabricmc:fabric-loader:0.17.3@jar")
    compileOnly("io.github.llamalad7:mixinextras-common:0.5.0") { isTransitive = false }
    extras("io.github.llamalad7:mixinextras-forge:0.5.0")
    if (srg) {
        mcp("de.oceanlabs.mcp:mcp_config:$mappingsVersion@zip")
        tools("net.fabricmc:tiny-remapper:0.15.0")
        tools("net.fabricmc:mapping-io:0.8.0")
    }
}

// Loom provides the mapped vanilla compile classpath only. Fabric intermediary
// names must never be written to a Forge distribution.
tasks.named("remapJar") { enabled = false }
tasks.jar {
    manifest.attributes("MixinConfigs" to "keel.mixins.json")
    from(extras) { into("META-INF/jarjar") }
    if (!srg) {
        archiveClassifier.set("")
        destinationDirectory.set(layout.buildDirectory.dir("libs"))
    }
}
if (srg) {
    val remapForge = tasks.register<JavaExec>("remapForge") {
        val tool = rootProject.file("build-logic/tools/RemapForge.java")
        val input = tasks.jar.flatMap { it.archiveFile }
        val output = layout.buildDirectory.file("libs/keel-${project.version}.jar")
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
    tasks.assemble { dependsOn(remapForge) }
}
