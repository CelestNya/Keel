# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project adheres to
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Changed

- Protocol 1 chunk records support sparse edits. Client snapshots hold up
  to 4096 ranges across visits and advertise up to 2048 nearby IDs. Update
  both endpoints together. Servers can disable delta history with
  `chunkCache.delta=false`.
- Adaptive spatial compression for uncached block palettes and a larger
  first BBR grant on short, unqueued paths. The unreleased protocol 1
  chunk format changed. Update both endpoints together.
- The chunk load probe can measure vanilla TCP and repeat logins with
  a separate terrain snapshot directory.
- New QUIC configurations use BBR. A per-player terrain byte budget limits
  chunk bursts as RTT rises. Existing controller settings remain in effect.

### Added

- Negotiated lossless entity and standalone light compression on QUIC,
  plus paired play traffic measurements after terrain loading.
- Shared terrain pacing across active BBR players, a shared UDP downlink
  in `keel-netsim` and concurrent chunk probes with per-player latency
  and stream fairness measurements.
- Keel protocol 1 with streaming zstd, small-batch bypass, flush consolidation
  and Minecraft login encryption outside compression.
- Semantic terrain and light deduplication, per-login client snapshots and
  view-aware scheduling for pending chunks.
- Cost-aware terrain snapshots, compact client manifests and movement-based
  chunk scheduling during fast travel.
- Location-aware snapshot offers, per-player QUIC chunk pacing and an opt-in
  Fabric 1.21.1 play ping benchmark under chunk load.
- QUIC/TCP connection racing, route migration, bounded replay and session
  recovery, localized recovery status and transport backpressure.
- Native core (`keel-core`): wire protocol, zstd stream codec, sans-IO session and a
  QUIC byte-stream transport built on quinn.
- JNI bindings (`keel-jni`) with explicit native registration, panic-to-exception
  conversion and log forwarding.
- Java core module: configuration, logging facade, native library loader.
- Stonecutter build with a Fabric 1.21.1 target.
- Servers (including "Open to LAN") bind a QUIC endpoint on the same UDP port as their
  TCP listener. Fabric 1.21.1 clients and servers use Minecraft's existing Netty initializers over QUIC.
- Automatic fallback to vanilla TCP on QUIC or Keel handshake failure, bounded
  transport queues and regression tests for the Netty bridge.
- Traffic measurement for every remote connection: uncompressed bytes per packet type,
  stream bytes and QUIC path statistics (RTT, loss, congestion window, MTU). Shown on
  the F3 screen and by the `/keel stats` and `/keel packets` commands.
- Packet traces (`/keel trace start|stop|status` or `trace.enabled`), and the
  `keel-trace` tool that compares vanilla zlib with zstd stream encodings on them.
- `keel-netsim`, a weak-network simulator for UDP and TCP on one port, and CI tests
  that run QUIC through loss, delay, outages and bandwidth limits.
