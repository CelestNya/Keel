# Changelog

## Unreleased

- Added streaming Zstd, compact uploads and play compression over Forge TCP on 1.7.10 and 1.12.2. Older terrain-only connections keep their original framing.
- Added negotiated byte deltas for sparse block entity and custom payload updates. See the [stream measurements](docs/benchmarks/updates.md).

## 0.1.0 — 2026-12-30

Initial public release.

Keel reduces multiplayer bandwidth and improves chunk delivery for Minecraft
1.7.10–26.4.1 across 98 Fabric, Forge and NeoForge builds. It provides QUIC
with short-outage recovery, Keel TCP from 1.16.5 onward, streaming Zstd
compression, persistent terrain caching and nearby chunk priority. In-game
diagnostics are available through F3 and `/keel` commands.

Some newer Minecraft targets and all NeoForge builds are experimental. See the
[version and protocol support](README.md#version-and-protocol-support) table for
supported loaders and Java requirements.

### Known issues

- Fabric 1.20.1 occasionally timed out before the TCP upgrade completed in
  loopback tests. Both the original and compact upload builds were affected.
- NeoForge 47.1.106 needed the FML early loading window disabled in the HUD
  test environment.
