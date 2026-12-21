<div align="center">

# Keel

**QUIC transport for Minecraft multiplayer.**

[![CI](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml/badge.svg)](https://github.com/nettest-mc/nettest/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

English · [简体中文](README.zh-CN.md)

</div>

> [!WARNING]
> Keel is an early alpha. Fabric 1.21.1 supports QUIC login and gameplay.
> QUIC uses streaming zstd before Minecraft's login encryption. TCP retains
> vanilla compression and encryption.

## Trying QUIC

Install the mod on both ends. Allow UDP on the Minecraft TCP port and join as
usual. The server logs `QUIC accepted from` and the client logs `QUIC connected to`.
A server-list ping can also open a QUIC stream. To verify gameplay, match the
server's accepted address and port to the player's login log.

- QUIC starts first. After `connect.tcpDelayMillis` (default 250 ms), TCP
  races a pending QUIC handshake. A QUIC failure starts TCP immediately.
  Only the first ready transport starts Minecraft. Set the delay to 0 to
  start both together or to the QUIC timeout to wait for QUIC first.
- A live connection can migrate
  within one IP family. After a QUIC idle timeout (8 s by default) or stateless
  reset, Keel allows up to 15 s to restore the stream on a new connection.
  The HUD shows recovery in progress and briefly confirms success.
  F3 and `/keel stats` show `recovering` or `resumed N`.
- The player stays in the world during recovery. Timeouts and queue limits
  still apply. Exiting the game, a kick or server restart ends the session.
  See [recovery limits](docs/architecture.md#session-recovery).
- Unmodified clients still use the original TCP listener.
- Press F3 to see the transport, RTT, loss and traffic rates. Operators can use
  `/keel stats`, `/keel packets` and `/keel trace`. See
  [Measuring network behaviour](docs/measurement.md).
- In `config/keel.properties`, set `quic.enabled=false` to disable QUIC or
  change `connect.quicTimeoutMillis` to tune the deadline. Set `quic.port` on
  both ends to use a separate UDP port. The default `0` follows the TCP port.
- `quic.resumeGraceSeconds` sets the local recovery budget from 0 to 15 seconds
  (default 15). Set it to 0 to disable recovery and local replay storage.
  Both ends must still be available for recovery to succeed.
- `compression.play=true` enables [lossless entity and light updates](docs/measurement.md#play-traffic)
  when both peers agree. Movement, rotation, velocity, teleport and standalone
  light updates keep their original order and frequency. Setting it to `false`
  on either endpoint disables this feature independently of chunk caching.
- `chunkCache.enabled=true` enables [chunk deduplication](docs/architecture.md#chunk-deduplication)
  when both ends support it. The cache holds up to 8 MiB of payload per
  connection on each side. Set it to `false` on either end to opt out.
  On a miss, Keel predicts nearby palette indices in supported sections
  and keeps the original literal if savings are small. Use matching builds
  at both ends. See the [vanilla comparison](docs/measurement.md#vanilla-comparison).
  F3 and `/keel stats` show range hits, snapshot references, patch counts, savings before
  zstd and session cache bytes.
- `chunkCache.delta=true` enables [sparse terrain updates](docs/measurement.md#terrain-revisits)
  when the client has a matching base. Each QUIC listener retains up to
  32 MiB of terrain and light payload shared across connections. Set this
  to `false` on the server to disable that history and patch transmission.
- `chunkCache.persistent=true` stores terrain and light ranges under
  `.keel/terrain/` on the client. Up to eight snapshots hold 16 MiB of data
  each. Spare slots preserve ranges from earlier visits. The client
  records coarse locations locally. Once it receives nearby terrain, it
  sends up to 32 KiB of range identifiers for the area to that server.
  Set it to `false` to disable storage and sharing. Delete the directory
  while the game is closed to clear existing snapshots.
- `chunks.prioritize=true` keeps nearby chunks first. At speed, the server
  prioritizes terrain along the player's travel direction, even when looking
  sideways. The server [paces batches](docs/measurement.md#play-latency-during-chunk-loading)
  using the QUIC congestion window, RTT and recent compressed sizes.
  When several players load terrain over BBR, the server shares the byte
  budget across active senders and responds to [queueing delay](docs/measurement.md#multiplayer-chunk-loads).
  Recovery and backpressure pause new QUIC batches.
- New configurations use `quic.congestion=bbr`. With `chunks.prioritize=true`,
  the server limits terrain bytes as RTT rises to keep play packets moving.
  Existing settings are preserved. Set `quic.congestion=bbr` on the server
  and restart to try it on an existing world. `cubic` and `newreno` remain
  available. Compare [chunk load times, play ping and UDP traffic](docs/measurement.md#comparing-congestion-controllers).
- Each end controls its outgoing zstd level with `compression.level` (default 3)
  and window with `compression.windowLog` (22, or 4 MiB). Keep this at or below
  the other end's `compression.maxPeerWindowLog` (24, or 16 MiB) to avoid fallback.

## Supported platforms

| Minecraft | Fabric | Forge | NeoForge |
|-----------|:------:|:-----:|:--------:|
| 1.21.1    | 🚧     |       | planned  |
| 1.20.1    | planned| planned |        |
| 1.16.5 / 1.18.2 | planned | planned | |
| 1.7.10 / 1.12.2 |  | planned |       |

Local builds include the host native library only. Use a matching build on each
machine. If loading fails, Keel disables itself and Minecraft uses TCP.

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
