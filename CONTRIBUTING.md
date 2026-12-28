# Contributing

[Architecture](docs/architecture.md) · [Wire protocol](docs/protocol.md) · [Measurement tools](docs/measurement.md)

## Development setup

- JDK 21+ for the IDE. Gradle itself runs on JDK 25 and downloads it automatically.
- Rust stable (`rustup` reads `native/rust-toolchain.toml`).

```sh
./gradlew build                                      # host JNI library, Java tests and all mod JARs
./gradlew :platform:modern:26.3-fabric:build         # one Minecraft and loader target
./gradlew :platform:legacy:1.12.2-forge:build       # Java 8 production JAR, login and tracking tests
./gradlew :platform:modern:1.21.1-fabric:runClient   # start a dev client
./gradlew :platform:modern:1.21.1-fabric:runServer   # start a dev server
```

On Windows use `gradlew.bat`. Local builds include the host library only. Find the
JARs in `platform/{modern,legacy}/versions/<minecraft>-<loader>/build/libs/`. For distribution,
follow the [cross-platform build guide](docs/native-bundles.md#cross-compiling-on-macos).

Run the Rust checks from `native/`:

```sh
cargo test --workspace --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo fmt --all --check
```

Each controller sets its active version in `platform/<controller>/stonecutter.gradle.kts`.

## Loader builds

Register game versions, loaders and shared capabilities in
[`Targets.kt`](build-logic/src/main/kotlin/keel/Targets.kt). Settings and both
Stonecutter controllers read this table. Keep loader dependencies and version
ranges in `platform/<controller>/versions/<minecraft>-<loader>/gradle.properties`.
Pin the Minecraft requirement to the target release. Define shared API
boundaries in [MinecraftApi.kt](build-logic/src/main/kotlin/keel/MinecraftApi.kt)
and expose them as Stonecutter constants in `Targets.kt`. Test both sides of
each boundary in `MinecraftApiTest`. Keep one-off changes local to the affected
mixin. The pre-PacketType lookup and pre-batch chunk tracking are selected
independently. Only the latter needs `src/1.20.1`.

`./gradlew build` runs the API boundary tests and checks each finished JAR
with `verifyModJar`. This verifies the game version, loader registration and
packaged mixin classes after remapping. Modern targets also compare the
keyboard, HUD and login hooks with mapped Minecraft bytecode. These checks
run without launching the game. Test production JARs with the
[loader checklist](docs/measurement.md#checking-a-loader-build) before listing a new target.

- Java 8 targets use `platform/legacy`. Test the finished production JARs on the
  pinned loaders. Forge 1.7.10 and 1.12.2 run LaunchWrapper transformations after
  FML remapping. On 1.16.5 use intermediary names for Fabric and SRG for Forge.
  `platform/legacy/src/descriptors` supplies compile-only packet interface names
  for the tracking mixin's array parameters. Keep these classes out of production JARs.
  `:java:netty:check` runs separate JVMs for Netty 4.0.10, 4.1.9, 4.1.25, 4.1.97,
  4.2.7, 4.2.15, 4.2.16 and 4.2.19.
  Verify both a cold login and a return visit to the same endpoint. See the
  [loader checklist](docs/measurement.md#checking-a-loader-build).
- Modern Fabric uses Loom. NeoForge 1.21.1 and 26.4 use ModDevGradle.
- Modern Forge and NeoForge 47 use `build.forge.gradle.kts`. Loom supplies the mapped
  Minecraft compile classpath. The loader supplies FML and Sponge Mixin, and
  JarJar embeds MixinExtras. Use `build` and test the resulting JAR in a real
  loader installation; Loom's development runs do not launch Forge.
- Both 1.20.1 FML targets run `remapForge` to translate Mojang member names and
  Mixin selectors to SRG. Forge 1.21.1 uses Mojang names directly. Only use the
  final files in `build/libs` for testing.

## Guidelines

- **Keep Minecraft code thin.** Mixins delegate to `java/netty` or `java/core`. Logic
  in those modules must stay Java 8 compatible and must not reference Minecraft
  classes.
- **Protocol changes** need an update to `docs/protocol.md` and a protocol version
  bump, plus tests in `keel-core`.
- **Native API changes** must keep `NativeBridge.java` and
  `keel-jni/src/natives/mod.rs` in sync.
- Rust code passes `cargo clippy -D warnings` and `cargo fmt`. Every `unsafe` block
  carries a `// SAFETY:` comment.
- Use [Conventional Commits](https://www.conventionalcommits.org/) for commit messages
  (`feat(quic): ...`, `fix(jni): ...`).

By contributing you agree that your contributions are licensed under the [MIT License](LICENSE).
