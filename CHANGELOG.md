# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project adheres to
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Negotiate per-session chunk deduplication on QUIC. Set `chunkCache.enabled=false`
  on either endpoint to opt out. F3 and `/keel stats` report cache usage.

### Changed

- Protocol revision 4 restores an interrupted QUIC stream on a new connection
  without repeating Minecraft login. Recovery is bounded by a 15 s grace
  period and a 2 MiB replay window per sender. Upgrade both ends together.
- Added recovery status and a resumption count to F3 and `/keel stats`.
- Show a localized recovery notice in the HUD. Configure the local grace
  period with `quic.resumeGraceSeconds` (0–15, default 15).
- Release confirmed replay data using optional QUIC progress datagrams.

- Race TCP after a configurable QUIC head start (250 ms by default).
- Shorten the QUIC keepalive interval to 500 ms and rebind the client
  endpoint on source IP changes or when a missing route returns.
- Attach native workers to the JVM before processing connection callbacks,
  including cleanup of cancelled attempts.

- Renamed the prototype to Keel. Use `config/keel.properties` and `/keel`.
  Existing trace files remain readable.
- Added event-driven QUIC write backpressure, a 1 MiB send window and a
  higher packet reordering threshold. Added an opt-in CUBIC/BBR comparison.
- QUIC revision 3 bypasses zstd for batches up to 16 bytes and consolidates
  adjacent flushes on the Netty event loop. Update both ends together.
- QUIC revision 2 uses streaming zstd with configurable per-direction windows
  and levels. Minecraft login encryption runs after compression. TCP is unchanged.

### Added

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
