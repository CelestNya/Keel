// Wraps the Cargo workspace so that `./gradlew build` produces a mod jar with natives.
//
// The library is staged as `natives/<os>-<arch>/<file>`, the layout expected by
// dev.keel.core.nativeio.NativeLibrary. Local builds default to the host target.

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
val libraryFile = os.getSharedLibraryName("keel_jni")
val mode = providers.gradleProperty("keel.natives").getOrElse("host")
val includeLinuxX64 = providers.gradleProperty("keel.linuxX64").map { it.toBooleanStrict() }.getOrElse(false)
val includeWindowsX64 = providers.gradleProperty("keel.windowsX64").map { it.toBooleanStrict() }.getOrElse(false)

val cargoBuild = tasks.register<Exec>("cargoBuild") {
    group = "build"
    description = "Builds the native library for the host platform."
    onlyIf { mode == "host" }
    workingDir = projectDir
    commandLine("cargo", "build", "--release", "--locked", "-p", "keel-jni")
    inputs.files(fileTree("crates")).withPropertyName("sources")
    inputs.files("Cargo.toml", "Cargo.lock")
    outputs.file("target/release/$libraryFile")
}

val cargoLinuxX64 = tasks.register<Exec>("cargoLinuxX64") {
    group = "build"
    description = "Cross-compiles the Linux x86_64 library with cargo-zigbuild."
    workingDir = projectDir
    commandLine("cargo", "zigbuild", "--release", "--locked", "-p", "keel-jni",
        "--target", "x86_64-unknown-linux-gnu.2.17")
    inputs.files(fileTree("crates")).withPropertyName("sources")
    inputs.files("Cargo.toml", "Cargo.lock", "rust-toolchain.toml")
    outputs.file("target/x86_64-unknown-linux-gnu/release/libkeel_jni.so")
}

val cargoWindowsX64 = tasks.register<Exec>("cargoWindowsX64") {
    group = "build"
    description = "Cross-compiles the Windows x86_64 library with MinGW-w64."
    workingDir = projectDir
    environment("CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER", "x86_64-w64-mingw32-gcc")
    commandLine("cargo", "build", "--release", "--locked", "-p", "keel-jni",
        "--target", "x86_64-pc-windows-gnu")
    inputs.files(fileTree("crates")).withPropertyName("sources")
    inputs.files("Cargo.toml", "Cargo.lock", "rust-toolchain.toml")
    outputs.file("target/x86_64-pc-windows-gnu/release/keel_jni.dll")
}

val stageNatives = tasks.register<Sync>("stageNatives") {
    group = "build"
    description = "Stages native libraries in the resource layout used at runtime."
    from(cargoBuild) { into("natives/$hostOs-$hostArch") }
    if (includeLinuxX64 && (hostOs != "linux" || hostArch != "x86_64")) {
        from(cargoLinuxX64) { into("natives/linux-x86_64") }
    }
    if (includeWindowsX64 && (hostOs != "windows" || hostArch != "x86_64")) {
        from(cargoWindowsX64) { into("natives/windows-x86_64") }
    }
    // Prebuilt binaries for other platforms (downloaded by CI) are merged in as-is.
    from(layout.projectDirectory.dir("prebuilt"))
    into(layout.buildDirectory.dir("staged"))
}

// Consumed by :java:core as an extra resource directory.
configurations.consumable("nativeResources")
artifacts.add("nativeResources", stageNatives.map { it.destinationDir }) { builtBy(stageNatives) }
