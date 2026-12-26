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
