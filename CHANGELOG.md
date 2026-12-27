# Changelog

## 0.1.0 — Unreleased

Keel adds QUIC and enhanced TCP to Minecraft: Java Edition. See the
[installation table](README.md#installation) for all 14 Minecraft and loader combinations.

The Java 8 builds support QUIC with streaming Zstd on Forge 1.7.10, 1.12.1,
1.12.2 and 1.16.5 and Fabric 1.16.5. Both 1.16.5 builds support enhanced TCP.
All five log stream totals at disconnect and support vanilla TCP fallback.

On supported versions from 1.20.1 onward:

- **Connections:** QUIC and TCP can connect in parallel. Players without Keel can use vanilla TCP. QUIC supports route migration and session recovery after short outages.
- **Compression:** Streaming Zstd reuses data across packets. Lossless encodings cover terrain, light, entity updates and repeated mod channel names.
- **Terrain:** Clients can reuse cached terrain across visits. Servers prioritize nearby chunks, account for travel direction and pace loading during interactions.
- **Diagnostics:** The traffic HUD and F3 show the active transport and traffic. Operators can inspect individual connections, chunk delivery, mod channels and server timings.

See [installation](README.md#installation), [configuration and privacy](docs/configuration.md) and [benchmark results](docs/benchmarks/README.md).
