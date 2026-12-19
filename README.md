<div align="center">

# NetTest

**QUIC transport and stream compression for Minecraft multiplayer.**

[![CI](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml/badge.svg)](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

English · [简体中文](README.zh-CN.md)

</div>

> [!WARNING]
> NetTest is in early development (`0.1.0-alpha`). The native transport and protocol
> work end to end in tests, but Minecraft is not wired to them yet.
> "NetTest" is a working title.

## What it does

NetTest is a client **and** server mod that replaces Minecraft's networking layer
without changing the game's protocol:

- **QUIC on the same port.** The server listens on UDP next to its usual TCP port. A
  client with NetTest tries QUIC first and falls back to TCP if QUIC fails or times out.
  Players without the mod, or on networks that block UDP, still connect over TCP.
- **Stream compression.** zstd contexts last for the whole connection and replace
  vanilla's per-packet zlib, so each batch can reuse data from earlier ones. This works
  over TCP as well.
- **Transparent to other mods.** Minecraft's own channel initializers and handlers run
  as usual, and mod packets are carried as-is.

## Supported platforms

| Minecraft | Fabric | Forge | NeoForge |
|-----------|:------:|:-----:|:--------:|
| 1.21.1    | 🚧     |       | planned  |
| 1.20.1    | planned| planned |        |
| 1.16.5 / 1.18.2 | planned | planned | |
| 1.7.10 / 1.12.2 |  | planned |       |

The native library targets Windows, Linux (glibc and musl), macOS and Android
launchers on x86_64 and aarch64. On any other platform, or if the library fails to
load, NetTest disables itself and the game uses vanilla networking.

## Building

Requirements: a JDK (Gradle downloads JDK 25 for itself) and a stable
[Rust toolchain](https://rustup.rs).

```sh
./gradlew build            # native library, Java modules and the mod jars
cd native && cargo test    # Rust unit and loopback tests
```

Mod jars are written to `platform/modern/versions/<version>/build/libs/`.

## Documentation

- [Architecture](docs/architecture.md): how the layers fit together
- [Wire protocol](docs/protocol.md): handshake, frames and security notes
- [Contributing](CONTRIBUTING.md)

## License

Licensed under the [Apache License 2.0](LICENSE).
