# Changelog

## 0.1.0 — Unreleased

Keel adds QUIC and enhanced TCP to Minecraft: Java Edition. See the
[installation table](README.md#installation) for all 15 Minecraft and loader combinations.

The Java 8 builds support QUIC with streaming Zstd on Forge 1.7.10, 1.12.1,
1.12.2 and 1.16.5 and Fabric 1.16.5. Both 1.16.5 builds support enhanced TCP.
All five support terrain snapshots, packet transforms, nearby chunk priority,
traffic overlays, diagnostics, traces and vanilla TCP fallback.

### Server traffic

- Extended the operator table and the local LAN host HUD to the five Java 8 builds. Both features now cover [all 15 targets](docs/support.md).
- Added optional traffic records to the Forge TCP terrain handshake while keeping the terrain suffix compatible with older peers.
- Restricted remote totals to entries on the server's OP list, including LAN worlds that allow all guests to run commands.

### Fabric 26.2

- Added Minecraft 26.2 (protocol 776) with Fabric Loader 0.20.1 or newer and Java 25.

### P1.6

- Reduced grid coding time and sender index storage. The [15-target replay](docs/benchmarks/p16.md#follow-up-on-all-15-targets) reports both costs separately.
- Extended the early login negotiation fix to Fabric API on 1.20.1, 1.21.1 and 26.3. If another mod has already installed vanilla packet compression, Keel skips its TCP upgrade query.
- Fixed an intermittent Forge 1.7.10 login timeout on TCP and QUIC. The server now publishes remote connections after channel activation.
- Added terrain negotiation to Forge TCP on 1.7.10 and 1.12.x. Both sides must enable TCP and the terrain cache.
- Added optional 1.7.10 bulk terrain layers, including the wide layout used by GT New Horizons. The client preserves inflated bytes, coordinates and masks. The local zlib stream can differ.
- Reduced per-connection dictionary storage across the 14 original targets. See [A/B measurements and CPU trade-offs](docs/benchmarks/p16.md).

### Features

- **Connections:** QUIC and TCP can connect in parallel on Netty 4.1 and later. Players without Keel can use vanilla TCP. QUIC supports route migration and session recovery after short outages.
- **Compression:** Streaming Zstd reuses data across packets. Lossless encodings cover terrain, light, entity updates and repeated mod channel names.
- **Terrain:** Clients can reuse cached terrain across visits. Servers prioritize nearby chunks. Versions with chunk batch acknowledgements also account for travel direction and pace loading during interactions.
- **Diagnostics:** All builds share the traffic comparison table, F3 network statistics and connection recovery indicators. The Forge 1.7.10 shortcuts work with LWJGL3ify. Operators can inspect individual connections, chunk delivery, mod channels and server timings.

See [installation](README.md#installation), [configuration and privacy](docs/configuration.md) and [benchmark results](docs/benchmarks/README.md).
