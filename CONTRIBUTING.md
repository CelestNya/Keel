# Contributing

Thanks for your interest in NetTest!

## Development setup

- JDK 21+ for the IDE. Gradle itself runs on JDK 25 and downloads it automatically.
- Rust stable (`rustup` reads `native/rust-toolchain.toml`).

```sh
./gradlew build                                      # everything, including tests
./gradlew :platform:modern:1.21.1-fabric:runClient   # start a dev client
./gradlew :platform:modern:1.21.1-fabric:runServer   # start a dev server
cd native && cargo test && cargo clippy --all-targets && cargo fmt --check
```

The active Stonecutter version is set in `platform/modern/stonecutter.gradle.kts`.

## Guidelines

- **Keep Minecraft code thin.** Mixins delegate to `java/netty` or `java/core`. Logic
  in those modules must stay Java 8 compatible and must not reference Minecraft
  classes.
- **Protocol changes** need an update to `docs/protocol.md` and a protocol version
  bump, plus tests in `nettest-core`.
- **Native API changes** must keep `NativeBridge.java` and
  `nettest-jni/src/natives/mod.rs` in sync.
- Rust code passes `cargo clippy -D warnings` and `cargo fmt`. Every `unsafe` block
  carries a `// SAFETY:` comment.
- Use [Conventional Commits](https://www.conventionalcommits.org/) for commit messages
  (`feat(quic): ...`, `fix(jni): ...`).

By contributing you agree that your contributions are licensed under the Apache
License 2.0.
