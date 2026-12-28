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

sourceSets.test { java.srcDir(project.parent!!.file("src/fabric/test")) }

// Use the named JAR and matching Loom game classes. Give Knot an isolated working
// directory and JVM so the audit never starts a game or touches a player's profile.
val auditMixins = tasks.register<JavaExec>("auditMixins") {
    group = "verification"
    description = "Apply the Fabric client and common mixins without starting Minecraft."
    val archive = tasks.jar.flatMap { it.archiveFile }
    classpath = sourceSets.test.get().output.classesDirs + configurations.runtimeClasspath.get() + files(archive)
    mainClass.set("dev.keel.mc.fabric.MixinAudit")
    javaLauncher = javaToolchains.launcherFor { languageVersion = java.toolchain.languageVersion }
    workingDir = layout.buildDirectory.dir("mixinAudit").get().asFile
    maxHeapSize = "512m"
    systemProperty("fabric.development", "true")
    val result = layout.buildDirectory.file("mixinAudit/passed")
    outputs.file(result)
    doFirst { workingDir.mkdirs() }
    doLast { result.get().asFile.writeText("OK\n") }
}
tasks.check { dependsOn(auditMixins) }
