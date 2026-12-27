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
