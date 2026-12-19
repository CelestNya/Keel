# Agent notes

## Build & verify

- Full build + tests: `./gradlew build` (Gradle runs on JDK 25 via
  `gradle/gradle-daemon-jvm.properties`; Stonecutter 0.10 and Loom 1.20 require it).
- Rust: `cd native && cargo test --workspace && cargo clippy --workspace --all-targets && cargo fmt --all --check`.
- JNI smoke tests: `./gradlew :java:core:test` (builds the host native library first).
- Dev server: `./gradlew :platform:modern:1.21.1-fabric:runServer` (needs `run/eula.txt`;
  the task already passes `nogui`).

## Conventions

- Java modules under `java/` target Java 8 (`options.release = 8`) and must not use
  Minecraft classes.
- Native method signatures live in two places that must match:
  `java/core/.../nativeio/NativeBridge.java` and `native/crates/nettest-jni/src/natives/mod.rs`.
- Calls into quinn that spawn tasks (`Endpoint::new`, `connect_with`) must run inside
  `runtime.enter()`; JNI calls arrive on plain Java threads.
- Code comments and docs are in English; README has a zh-CN translation.
