plugins {
    id("nettest.java-library")
}

description = "Netty integration: QUIC channels, the session codec and transport selection."

dependencies {
    api(project(":java:core"))
    // Provided by Minecraft at runtime; compiled against the oldest 4.1 we support.
    compileOnly(libs.netty.transport)
    compileOnly(libs.netty.codec)
    testImplementation(libs.netty.transport)
    testImplementation(libs.netty.codec)
}

// TraceWriterTest compares its output with the fixture read by nettest-tools' Rust tests.
// Regenerate it with `./gradlew :java:netty:test -PupdateFixtures`.
tasks.test {
    val fixtures = rootProject.layout.projectDirectory.dir("native/crates/nettest-tools/tests/fixtures")
    systemProperty("nettest.fixtures", fixtures.asFile.absolutePath)
    if (providers.gradleProperty("updateFixtures").isPresent) {
        systemProperty("nettest.updateFixtures", "true")
    }
}
