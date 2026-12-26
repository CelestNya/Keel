# Changelog

## 0.1.0 — Unreleased

Keel adds QUIC and enhanced TCP to Minecraft: Java Edition. It supports Fabric on
1.20.1, 1.21.1, 26.3 and 26.4, Forge on 1.20.1 and 1.21.1, and experimental
NeoForge builds on 1.20.1, 1.21.1 and 26.4.

- **Connections:** QUIC and TCP can connect in parallel. Players without Keel can use vanilla TCP. QUIC supports route migration and session recovery after short outages.
- **Compression:** Streaming Zstd reuses data across packets. Lossless encodings cover terrain, light, entity updates and repeated mod channel names.
- **Terrain:** Clients can reuse cached terrain across visits. Servers prioritize nearby chunks, account for travel direction and pace loading during interactions.
- **Diagnostics:** The traffic HUD and F3 show the active transport and traffic. Operators can inspect individual connections, chunk delivery, mod channels and server timings.

See [installation](README.md#installation), [configuration and privacy](docs/configuration.md) and [benchmark results](docs/benchmarks/README.md).
