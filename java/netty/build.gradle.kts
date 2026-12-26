import com.sun.tools.attach.VirtualMachine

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

// Run against a separately started local server through keel-netsim.
tasks.register<JavaExec>("chunkLoadProbe") {
    group = "verification"
    description = "Measure stream bytes and play ping during chunk loading on a local offline 1.21.1 server."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.keel.netty.benchmark.ChunkLoadProbe")
    systemProperty("keel.probe.vanilla", providers.gradleProperty("probeVanilla").getOrElse("false"))
    systemProperty("keel.probe.tcp", providers.gradleProperty("probeTcp").getOrElse("false"))
    systemProperty("keel.probe.actions", providers.gradleProperty("probeActions").getOrElse("false"))
    systemProperty("keel.probe.rounds", providers.gradleProperty("probeRounds").getOrElse("1"))
    providers.gradleProperty("probeCacheDir").orNull?.let { systemProperty("keel.probe.cacheDir", rootProject.file(it)) }
    systemProperty("keel.probe.players", providers.gradleProperty("probePlayers").getOrElse("1"))
    providers.gradleProperty("probeServerPid").orNull?.let { pid ->
        doFirst {
            val vm = VirtualMachine.attach(pid)
            try {
                systemProperty("keel.probe.jmx", vm.startLocalManagementAgent())
            } finally {
                vm.detach()
            }
        }
    }
    providers.gradleProperty("probeSecondPort").orNull?.let { systemProperty("keel.probe.secondPort", it) }
    systemProperty("keel.probe.flight", providers.gradleProperty("probeFlight").getOrElse("false"))
    providers.gradleProperty("probePlaySeconds").orNull?.let { systemProperty("keel.probe.playSeconds", it) }
    providers.gradleProperty("probeSecondConfig").orNull?.let {
        systemProperty("keel.probe.secondConfig", rootProject.file(it))
    }
    args(providers.gradleProperty("probePort").getOrElse("25566"))
    args(providers.gradleProperty("probeChunks").getOrElse("160"))
    providers.gradleProperty("probeConfig").orNull?.let { args(rootProject.file(it)) }
}
