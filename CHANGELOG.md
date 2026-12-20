# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project adheres to
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Native core (`nettest-core`): wire protocol, zstd stream codec, sans-IO session and a
  QUIC byte-stream transport built on quinn.
- JNI bindings (`nettest-jni`) with explicit native registration, panic-to-exception
  conversion and log forwarding.
- Java core module: configuration, logging facade, native library loader.
- Stonecutter build with a Fabric 1.21.1 target.
- Servers (including "Open to LAN") bind a QUIC endpoint on the same UDP port as their
  TCP listener. Fabric 1.21.1 clients and servers use Minecraft's existing Netty initializers over QUIC.
- Automatic fallback to vanilla TCP on QUIC or NetTest handshake failure, bounded
  transport queues and regression tests for the Netty bridge.
- Traffic measurement for every remote connection: uncompressed bytes per packet type,
  stream bytes and QUIC path statistics (RTT, loss, congestion window, MTU). Shown on
  the F3 screen and by the `/nettest stats` and `/nettest packets` commands.
- Packet traces (`/nettest trace start|stop|status` or `trace.enabled`), and the
  `nettest-trace` tool that compares vanilla zlib with zstd stream encodings on them.
- `nettest-netsim`, a weak-network simulator for UDP and TCP on one port, and CI tests
  that run QUIC through loss, delay, outages and bandwidth limits.
