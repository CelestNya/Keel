# Changelog

## 0.1.0 — Unreleased

Keel builds [98 Minecraft and loader combinations](README.md#version-and-protocol-support).
New targets and all NeoForge builds are experimental.

### Connections and compression

- Added QUIC with path migration and recovery after short outages. Vanilla TCP remains available for players without Keel.
- Added streaming Zstd over QUIC on all supported versions and over Keel TCP from 1.16.5 onward.
- Added [compact uploads](docs/benchmarks/uplink.md) for repeated and partially changed short batches. Both peers must negotiate the feature.
- Added terrain reuse over Forge TCP on 1.7.10 and 1.12.2 while preserving Minecraft framing and compression.
- Added lossless encoding for terrain, light, entity updates and repeated mod channel names, including support for wide terrain layers in GT New Horizons.
- Reduced [terrain processing time and sender dictionary storage](docs/benchmarks/p16.md#follow-up-on-all-15-targets).

### Chunk delivery and diagnostics

- Fixed [Keel TCP chunk pacing](docs/benchmarks/README.md#tcp-only-hosting) on high-latency connections in 1.21.1, 26.2, 26.3 and 26.4. The server now accounts for the login round trip when interpreting batch acknowledgements.
- Allowed [low-latency BBR groups](docs/benchmarks/multiplayer.md) to keep their initial terrain rate while mean server tick time stays below 35 ms.
- Added persistent terrain caching and nearby chunk priority. Versions with chunk batch acknowledgements also support pacing, flight prediction and deferred delivery.
- Added a traffic HUD, F3 diagnostics, recovery indicators, server commands and opt-in packet traces. Forge 1.7.10 shortcuts support LWJGL3ify.
- Added [server totals](docs/measurement.md#operator-traffic) for LAN hosts and remote operators on every build. Remote access requires an OP list entry and a compatible Keel connection.

### Login fixes

- Fixed an intermittent Forge 1.7.10 login timeout on TCP and QUIC by registering connections after channel activation.
- Negotiated Keel before Fabric API enables vanilla compression on 1.20.1, 1.21.1, 26.2 and 26.3. Keel skips its TCP upgrade if another mod has already enabled packet compression.

### Compatibility

- Fixed a crash when creating or loading worlds with Pluto 0.0.9 on Forge 1.19.2. Keel preserves Pluto's spiral chunk order when Pluto replaces the vanilla tracking calls.
- Fixed encrypted QUIC logins to Forge 1.19.2 hosts running Pluto 0.0.9. Pluto still handles TCP encryption.
- Fixed a second compression layer during Forge 1.19.2 login with the Fabric Networking API Reforged bundled by ServerTick Reforged.
- Added the Keel icon and a banner adapted from the README to Catalogue on Forge and NeoForge.
- Kept Simple Voice Chat on its existing UDP port when QUIC binds the LAN port. The host can check both ports with `/keel status`.
- Keel now skips the TCP upgrade if a mod removes the framing handlers. On modern servers, `/keel status` reports why affected connections stayed on vanilla TCP.
- Added Minecraft 26.4.1 builds for Fabric, Forge and NeoForge (Java 25, protocol 779).
- Added 60 builds across Minecraft 1.20.1–26.4. Fabric and NeoForge cover every release in that range. Forge has no upstream release for 1.20.5 or 1.21.2.
- Added 21 builds across Minecraft 1.17–1.20: 11 Fabric and 10 Forge. Forge starts at 1.17.1.
- Passed Windows x86-64 loopback checks on all 21 new builds and retested the five combinations affected by the shared class-loader fix.
- Added support for fixed-size palettes without a fluid count on 1.21.5–1.21.11, and for the separate fluid count on 26.1–26.1.2.
- Retired the Forge 1.12.1 build. Minecraft 1.12.2 remains supported.
- Restricted the Fabric 1.21.1 JAR to Minecraft 1.21.1. Its previous metadata allowed later 1.21.x releases with incompatible client hooks.

### Known issues

- Fabric 1.20.1 occasionally timed out before the TCP upgrade completed in [loopback tests](docs/benchmarks/uplink.md#compatibility-checks). Both the original and compact upload builds were affected.
- NeoForge 47.1.106 needed the FML early loading window disabled in the [HUD test environment](docs/support.md#hud-validation).
