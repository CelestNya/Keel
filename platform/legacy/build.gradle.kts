import keel.gameFor

plugins { id("keel.minecraft") }

base.archivesName = "ascherslink"

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

val minecraft = sc.current.version
val fabric = name.endsWith("-fabric")
val game = gameFor(name)
val launchWrapper = game.launchWrapper
val netty = requireNotNull(game.netty)
// Netty 4.1's netty-all is an empty aggregate jar; use the concrete modules.
val nettyModules = if (game.netty40) listOf("io.netty:netty-all:$netty.Final@jar") else listOf(
    "io.netty:netty-buffer:$netty.Final",
    "io.netty:netty-codec:$netty.Final",
    "io.netty:netty-codec-http:$netty.Final",
    "io.netty:netty-codec-http2:$netty.Final",
    "io.netty:netty-codec-socks:$netty.Final",
    "io.netty:netty-common:$netty.Final",
    "io.netty:netty-handler:$netty.Final",
    "io.netty:netty-handler-proxy:$netty.Final",
    "io.netty:netty-resolver:$netty.Final",
    "io.netty:netty-transport:$netty.Final",
    "io.netty:netty-transport-native-unix-common:$netty.Final",
)

repositories {
    mavenCentral()
    maven("https://maven.minecraftforge.net/") {
        content { includeGroup("net.minecraftforge"); includeGroup("org.spongepowered") }
        metadataSources { artifact() }
    }
    maven("https://libraries.minecraft.net/") { content { includeGroup("net.minecraft"); includeGroup("com.mojang") } }
    maven("https://maven.fabricmc.net/") { content { includeGroup("net.fabricmc") } }
}

// The targets use production class names. No game classes or loader dependencies are bundled.
dependencies {
    for (module in nettyModules) compileOnly(module)
    compileOnly("org.apache.logging.log4j:log4j-api:2.19.0@jar")
    if (!launchWrapper) compileOnly("com.mojang:brigadier:1.0.17@jar")
    if (!fabric) compileOnly("net.minecraftforge:forge:${property("deps.forge")}:universal@jar")
    if (launchWrapper) {
        // Optional local 1.7.10 SRG-declaration jars for type-safe GUI subclasses (compileOnly, never bundled).
        // Only added when sibling ../mc-libs jars exist, so standalone checkouts without them still configure.
        for (jarName in listOf("mc-1.7.10-srg.jar", "lwjgl-2.9.1.jar", "guava-17.0.jar", "authlib-1.5.21.jar")) {
            val localJar = rootDir.parentFile.resolve("mc-libs/$jarName")
            if (localJar.isFile) compileOnly(files(localJar))
        }
        compileOnly("net.minecraft:launchwrapper:1.12@jar")
        compileOnly("org.ow2.asm:asm-all:5.0.3@jar")
        testImplementation(platform(libs.junit.bom))
        testImplementation(libs.junit.jupiter)
        testRuntimeOnly(libs.junit.launcher)
        testImplementation("net.minecraft:launchwrapper:1.12@jar")
        testImplementation("org.ow2.asm:asm-all:5.0.3@jar")
        for (module in nettyModules) testImplementation(module)
        val localSrgForTest = rootDir.parentFile.resolve("mc-libs/mc-1.7.10-srg.jar")
        if (localSrgForTest.isFile) testImplementation(files(localSrgForTest))
        testRuntimeOnly("org.apache.logging.log4j:log4j-api:2.19.0@jar")
    } else if (fabric) {
        compileOnly("net.fabricmc:fabric-loader:${property("deps.fabric_loader")}@jar")
        compileOnly("net.fabricmc:sponge-mixin:0.16.5+mixin.0.8.7@jar")
    } else {
        compileOnly("org.spongepowered:mixin:0.8.4@jar")
        compileOnly("org.apache.commons:commons-lang3:3.8.1@jar")
    }
}

if (launchWrapper) {
    sourceSets.test { java.srcDir(project.parent!!.file("src/launchwrapper/test")) }
    tasks.test { useJUnitPlatform() }
}

// Match the production screen and packet descriptors without shipping any game classes.
// AschersLink: the launchWrapper (1.7.10) target compiles against the real SRG jars in ../mc-libs;
// the stubs above only cover the field/type surface of the modern screen and must not shadow them.
if (!launchWrapper) {
    val descriptors = sourceSets.create("descriptors")
    dependencies { compileOnly(descriptors.output) }
}

// FML reads these annotations before it has loaded the mod metadata.
val legacyVersions = tasks.register<Sync>("legacyVersions") {
    val values = mapOf("minecraft" to minecraft, "modVersion" to project.property("mod.version"))
    inputs.properties(values)
    from(project.parent!!.file("src/launchwrapper/templates")) { expand(values) }
    into(layout.buildDirectory.dir("generated/legacyVersions"))
}

// Use the same traffic and debug labels on every loader, including the .lang era.
tasks.processResources {
    if (launchWrapper) {
        from(rootProject.tasks.named("generateHudLabels")) { into("assets/keel/lang") }
        if (!game.cpwFml) from(project.parent!!.file("src/launchwrapper/pack.mcmeta"))
    } else from(rootProject.file("platform/modern/src/main/resources/assets/keel/lang")) {
        into("assets/keel/lang")
    }
}

sourceSets.main {
    if (launchWrapper) {
        java.srcDir(legacyVersions)
        java.exclude("**/mixin/**", "**/KeelForge.java", "**/LoginInitializer.java")
        resources.exclude("*.mixins.json", "META-INF/mods.toml", "pack.mcmeta")
        resources.srcDir(project.parent!!.file("src/launchwrapper/resources"))
    } else java.exclude("**/launchwrapper/**")
}

tasks.jar {
    if (launchWrapper) manifest.attributes(
        "FMLCorePlugin" to "dev.keel.legacy.launchwrapper.KeelPlugin",
        "FMLCorePluginContainsFMLMod" to "true",
        "Implementation-Version" to project.version.toString(),
    ) else if (!fabric) manifest.attributes("MixinConfigs" to "keel.legacy.mixins.json")
}

if (game.cpwFml) tasks.jar {
    rename("en_us.lang", "en_US.lang")
    rename("zh_cn.lang", "zh_CN.lang")
}
