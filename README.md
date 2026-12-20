<div align="center">

# NetTest

**QUIC transport for Minecraft multiplayer.**

[![CI](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml/badge.svg)](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

English · [简体中文](README.zh-CN.md)

</div>

> [!WARNING]
> NetTest is an early alpha. Fabric 1.21.1 supports QUIC login and gameplay.
> Minecraft still handles compression and encryption. The native zstd codec is
> available in tests only. "NetTest" is a working title.

## Trying QUIC

Install the mod on both ends. Allow UDP on the Minecraft TCP port and join as
usual. The server logs `QUIC accepted from` and the client logs `QUIC connected to`.
A server-list ping can also open a QUIC stream. To verify gameplay, match the
server's accepted address and port to the player's login log.

- The client waits up to 1500 ms for QUIC and a compatible NetTest reply, then
  tries vanilla TCP. A dropped game connection is never replayed over TCP.
- Unmodified clients still use the original TCP listener.
- Press F3 to see the transport, RTT, loss and traffic rates. Operators can use
  `/nettest stats`, `/nettest packets` and `/nettest trace`. See
  [Measuring network behaviour](docs/measurement.md).
- In `config/nettest.properties`, set `quic.enabled=false` to disable QUIC or
  change `connect.quicTimeoutMillis` to tune the deadline. Set `quic.port` on
  both ends to use a separate UDP port. The default `0` follows the TCP port.

## Supported platforms

| Minecraft | Fabric | Forge | NeoForge |
|-----------|:------:|:-----:|:--------:|
| 1.21.1    | 🚧     |       | planned  |
| 1.20.1    | planned| planned |        |
| 1.16.5 / 1.18.2 | planned | planned | |
| 1.7.10 / 1.12.2 |  | planned |       |

Local builds include the host native library only. Use a matching build on each
machine. If loading fails, NetTest disables itself and Minecraft uses TCP.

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
- [Measuring network behaviour](docs/measurement.md): statistics, packet traces and
  the weak-network simulator
- [Contributing](CONTRIBUTING.md)

## License

Licensed under the [Apache License 2.0](LICENSE).
