// Conventions for the loader-independent Java modules (java/core, java/netty).
// They target Java 8 so that the same jars run on every supported Minecraft version.
plugins {
    `java-library`
}

group = providers.gradleProperty("mod.group").get()
version = providers.gradleProperty("mod.version").get()

repositories {
    mavenCentral()
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(21)
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 8
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-options,-serial", "-Werror"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

val libs = versionCatalogs.named("libs")
dependencies {
    "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testRuntimeOnly"(libs.findLibrary("junit-launcher").get())
}
