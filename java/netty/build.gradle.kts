plugins {
    id("keel.java-library")
}

description = "Netty integration: QUIC channels, the session codec and transport selection."

dependencies {
    api(project(":java:core"))
    // Provided by Minecraft at runtime; compiled against the oldest 4.1 we support.
    compileOnly(libs.netty.transport)
    compileOnly(libs.netty.codec)
    compileOnly(libs.netty.handler)
    testImplementation(libs.netty.transport)
    testImplementation(libs.netty.codec)
    testImplementation(libs.netty.handler)
}

// TraceWriterTest compares its output with the fixture read by keel-tools' Rust tests.
// Regenerate it with `./gradlew :java:netty:test -PupdateFixtures`.
tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("native/crates/keel-tools/tests/fixtures")
    systemProperty("keel.fixtures", fixtures.asFile.absolutePath)
    if (providers.gradleProperty("updateFixtures").isPresent) {
        systemProperty("keel.updateFixtures", "true")
    }
}
