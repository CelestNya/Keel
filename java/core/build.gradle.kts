plugins {
    id("keel.java-library")
    alias(libs.plugins.shadow)
}

description = "Loader-independent runtime: configuration, logging and the native bridge."

val natives = configurations.dependencyScope("natives")
val nativesPath = configurations.resolvable("nativesPath") { extendsFrom(natives.get()) }

dependencies {
    natives(project(path = ":native", configuration = "nativeResources"))
    implementation(libs.xz)
}

tasks.shadowJar {
    // Don't let another mod's older XZ decoder handle our ARM64 filter.
    relocate("org.tukaani.xz", "dev.keel.internal.xz")
    exclude("META-INF/versions/**", "module-info.class")
}

sourceSets.main {
    resources.srcDir(nativesPath)
}

tasks.test {
    systemProperty("keel.test.release", providers.gradleProperty("keel.natives").get() != "host")
}
