import groovy.json.JsonSlurper

plugins { base }

tasks.check { dependsOn(gradle.includedBuild("build-logic").task(":test")) }

// LaunchWrapper uses .lang files. Bare Fabric Loader can also read these directly
// when no resource loader has registered the mod's language pack.
tasks.register("generateHudLabels") {
    val languages = layout.projectDirectory.dir("platform/modern/src/main/resources/assets/keel/lang")
    val output = layout.buildDirectory.dir("generated/hudLabels")
    inputs.dir(languages).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(output)
    doLast {
        val dir = output.get().asFile
        dir.mkdirs()
        for (file in languages.asFile.listFiles().orEmpty().filter { it.extension == "json" }) {
            val values = (JsonSlurper().parse(file, "UTF-8") as Map<*, *>).filterKeys {
                val key = it.toString()
                key.startsWith("key.keel.") || key.startsWith("keel.traffic.") ||
                    key.startsWith("keel.debug.") || key.startsWith("keel.recovery.")
            }
            val lines = values.entries.joinToString("\n") { "${it.key}=${it.value}" }
            dir.resolve("${file.nameWithoutExtension}.lang").writeText("keel.name=Keel\n$lines\n")
        }
    }
}

// The same PNG is packaged by every loader and Minecraft version.
tasks.register<Exec>("generateModIcon") {
    val renderer = layout.projectDirectory.file("build-logic/tools/RenderIcon.java")
    val svg = layout.projectDirectory.file("docs/keel.svg")
    val icon = layout.buildDirectory.file("generated/keel/icon.png")
    inputs.files(renderer, svg).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(icon)
    commandLine(
        File(System.getProperty("java.home"), "bin/java"), "-Djava.awt.headless=true",
        renderer.asFile, svg.asFile, icon.get().asFile,
    )
}

tasks.register<Sync>("collectModJars") {
    group = "distribution"
    description = "Collects one cross-platform jar per Minecraft version and loader."
    val mode = providers.gradleProperty("keel.natives")
    doFirst {
        check(mode.get() != "host") { "Use -Pkeel.natives=release to build the distribution jars." }
    }
    for (node in project(":platform:modern").subprojects + project(":platform:legacy").subprojects) {
        dependsOn("${node.path}:build")
        from(node.layout.buildDirectory.dir("libs")) {
            include("keel-${project.property("mod.version")}+${node.name}.jar")
        }
    }
    into(layout.buildDirectory.dir("bundles"))
}

// Settings creates these nodes from keel.games. Export them without configuring
// every Loom project so a local release preview needs no Minecraft downloads.
tasks.register("releaseTargets") {
    group = "distribution"
    val names = listOf("legacy", "modern").flatMap { controller ->
        project(":platform:$controller").subprojects.map { it.name }
    }.sorted()
    val output = layout.buildDirectory.file("release/targets.txt")
    inputs.property("targets", names)
    outputs.file(output)
    doLast {
        check(names.isNotEmpty() && names.distinct().size == names.size)
        output.get().asFile.writeText(names.joinToString("\n", postfix = "\n"))
    }
}
