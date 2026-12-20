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
