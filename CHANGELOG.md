# Changelog

## 0.1.0 — 2026-12-30

Initial release for Minecraft 1.7.10, 1.12.2 and 1.16.5 through 26.4.1.

- Connect over QUIC or Keel TCP with streaming Zstd compression. QUIC can resume a session after a short outage.
- Reuse cached terrain across visits and load nearby chunks first. Keel also compresses entity movement, block entity updates and mod data.
- Check connection and traffic statistics with F3, F3 + K and the `/keel` commands.

See [version support](docs/support.md) for the 98 Fabric, Forge and NeoForge builds, Java requirements and experimental targets.

### Known issues

- Fabric 1.20.1 occasionally timed out before the TCP upgrade in loopback tests.
- NeoForge 47.1.106 required disabling the FML early loading window in the HUD test environment.
