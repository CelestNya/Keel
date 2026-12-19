// Wraps the Cargo workspace so that `./gradlew build` produces a mod jar with natives.
//
// The library is staged as `natives/<os>-<arch>/<file>`, the layout expected by
// dev.nettest.core.nativeio.NativeLibrary. CI builds every target separately and
// merges the staged directories; locally only the host target is built.

import org.gradle.internal.os.OperatingSystem

val os: OperatingSystem = OperatingSystem.current()
val hostOs = when {
    os.isWindows -> "windows"
    os.isMacOsX -> "macos"
    else -> "linux"
}
val hostArch = when (val arch = System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x86_64"
    "aarch64", "arm64" -> "aarch64"
    else -> arch
}
val libraryFile = os.getSharedLibraryName("nettest_jni")
val mode = providers.gradleProperty("nettest.natives").getOrElse("host")

val cargoBuild by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds the native library for the host platform."
    onlyIf { mode == "host" }
    workingDir = projectDir
    commandLine("cargo", "build", "--release", "--locked", "-p", "nettest-jni")
    inputs.files(fileTree("crates")).withPropertyName("sources")
    inputs.files("Cargo.toml", "Cargo.lock")
    outputs.file("target/release/$libraryFile")
}

val stageNatives by tasks.registering(Sync::class) {
    group = "build"
    description = "Stages native libraries in the resource layout used at runtime."
    from(cargoBuild) { into("natives/$hostOs-$hostArch") }
    // Prebuilt binaries for other platforms (downloaded by CI) are merged in as-is.
    from(layout.projectDirectory.dir("prebuilt"))
    into(layout.buildDirectory.dir("staged"))
}

// Consumed by :java:core as an extra resource directory.
configurations.consumable("nativeResources")
artifacts.add("nativeResources", stageNatives.map { it.destinationDir }) { builtBy(stageNatives) }
