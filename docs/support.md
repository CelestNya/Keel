# Minecraft versions and network support

[Installation](../README.md#installation) · [Loader versions](#loader-versions) · [简体中文](../README.zh-CN.md#版本与协议支持) · [Configuration](configuration.md) · [Wire protocol](protocol.md)

Match the Minecraft version and loader on each machine. Keel does not
translate between game versions or loaders.

## Support goals

We plan to maintain 1.7.10 and 1.12.2 and expand coverage across the
Minecraft releases from 1.16.5 through 26.4. The table below tracks
current builds. Use the exact game version listed for your loader.

## Loader versions

Use 64-bit Java. A dash means there is no build for that loader. All
NeoForge builds are experimental. For example, a Fabric server on
Minecraft 1.21.1 needs Fabric Loader 0.15.0 or newer and a Keel JAR
ending in `+1.21.1-fabric.jar`.

| Minecraft | Java | Fabric Loader | Forge | NeoForge |
|---|---:|---|---|---|
| 1.7.10 | 8 | — | 10.13.4.1614 | — |
| 1.12.2 | 8 | — | 14.23.5.2864 | — |
| 1.16.5 | 8 | ≥ 0.17.3 | 36.2.42 | — |
| 1.20.1 | 17 | ≥ 0.15.0 | ≥ 47.4.23, < 48 | 47.1.106 |
| 1.21.1 | 21 | ≥ 0.15.0 | ≥ 52.1.22, < 53 | ≥ 21.1.215, < 21.2 |
| 26.2 | 25 | ≥ 0.20.1 | — | — |
| 26.3 | 25 | ≥ 0.20.1 | — | — |
| 26.4 | 25 | ≥ 0.20.1 | — | 26.4.0.34-beta |

## Game protocols

The protocol numbers below identify Minecraft Java Edition versions.
[Keel's wire protocol](protocol.md) is revision 1.

| Minecraft | Protocol | Loaders | Java | Terrain layout | Nearby chunk priority | Batch ACK, pacing and flight deferral |
|---|---:|---|---:|---|---|---|
| 1.7.10 | 5 | Forge | 8 | Anvil, single and bulk chunks including wide GTNH layers | Per-player bulk list | No |
| 1.12.2 | 340 | Forge | 8 | Palettes with inline light | Shared load and send queues | No |
| 1.16.5 | 754 | Fabric, Forge | 8 | Named NBT heightmaps, masked light packets | Newly tracked positions | No |
| 1.20.1 | 763 | Fabric, Forge, NeoForge | 17 | Named NBT heightmaps | Newly tracked positions | No |
| 1.21.1 | 767 | Fabric, Forge, NeoForge | 21 | Unnamed NBT heightmaps | Pending batches | Yes |
| 26.2 | 776 | Fabric | 25 | Numeric heightmaps, 64 biome cells per section | Pending batches | Yes |
| 26.3 | 777 | Fabric | 25 | Numeric heightmaps, 64 biome cells per section | Pending batches | Yes |
| 26.4 | 778 | Fabric, NeoForge | 25 | Numeric heightmaps, 4,096 biome cells per section | Pending batches | Yes |

A [release bundle](native-bundles.md#runtime-requirements)
targets 12 native platforms. A local build normally includes just the build host's
library. A missing native library leaves vanilla TCP available.

## Transport features

| Feature | QUIC over UDP | Forge TCP on 1.7.10 and 1.12.2 | Keel TCP from 1.16.5 | Vanilla TCP |
|---|---|---|---|---|
| Negotiation | QUIC and Keel hello | Forge `REGISTER` | Minecraft login query and Keel hello | Minecraft login |
| Compression | Streaming Zstd | Minecraft framing and original compression | Streaming Zstd | Minecraft defaults |
| [Compact uplink](protocol.md#compact-uplink) | Yes | No | Yes | No |
| Short-outage recovery | Up to 15 s after loss detection by default | No | No | No |
| Terrain reuse, saved snapshots and regional offers | Yes | Yes | Yes | No |
| Entity updates and repeated mod channel headers | Yes | No | Yes | No |
| Nearby chunk priority | Yes | Yes | Yes | No Keel scheduling |
| Batch pacing and flight prediction | 767, 776, 777, 778 | No | 767, 776, 777, 778 | No Keel scheduling |
| Adaptive terrain Zstd | Optional, except 763 | No | No | No |
| Personal HUD on a Keel client | Measured and estimated | Measured and estimated | Measured and estimated | Measured only |
| Remote OP table | Hello bit 10 | Separate HUD markers | Hello bit 10 | No |
| Counted by the LAN host or a Keel server | Yes | Yes | Yes | Yes |

Both ends must support a feature for Keel to enable it. Compact uploads
require hello bit 12 on both peers. The client sends small updates immediately
and falls back to the original framing with older peers.

Keep TCP available for ordinary clients and fallback. Forward UDP on the same
port for QUIC unless both peers set a separate `quic.port`. A TCP-only tunnel
can carry Keel TCP if it preserves the byte stream. A proxy that interprets
Minecraft packets may require [vanilla TCP](configuration.md#common-setups).
Protocol 5 ends the QUIC attempt before starting TCP. Other supported clients
can race the two connections after a default 250 ms head start for QUIC.

- **Forge TCP on 5 and 340** requires `tcp.enabled=true` and
  `chunkCache.enabled=true` on both sides. A terrain-only peer can still use
  the [terrain handshake](protocol.md#forge-tcp-terrain) without receiving HUD
  records. On protocol 5, bulk layers preserve the inflated terrain and metadata.
  The client can reconstruct different zlib bytes.
- **Streaming TCP** uses a [login query](protocol.md#tcp-login-upgrade) before
  vanilla packet compression starts. A missing or declined query leaves vanilla
  TCP active. Protocol 778 also has a separate login options acknowledgement.
- **Adaptive compression** defaults to off. Both peers must opt in and enable
  terrain caching. The server must use level 3. Java 8 builds default to level 6
  and use queue depth and RTT when configured for level 3. Protocol 763 lacks
  the pressure signal. Newer builds use the QUIC batch pacer.
- **Batch scheduling** uses Minecraft's existing ACKs. Keel TCP uses write
  pressure and ACK timing. QUIC also uses congestion window, RTT and queued
  bytes. Both can defer distant chunks behind a flying player for up to ten
  ticks. See [scheduling](architecture.md#scheduling) and [settings](configuration.md#server-chunk-scheduling).

## Who sees server totals?

Open the HUD with `F3` + `K` or `\`. A LAN host sees the local server table
after publishing the world. A remote operator sees it below the personal table
when both peers agreed to the [traffic feed](protocol.md#operator-traffic-hud).
The server checks its OP list every second. Allowing commands for LAN guests
alone grants no access. The host needs no subscription.

The count is **remote Keel sessions / all remote sessions**. A host with one
guest on ordinary TCP sees **0/1**. The local memory connection contributes
no player or bytes. After a guest disconnects, the count falls and the bytes
remain until the server stops. See [measurement rules and transfer costs](measurement.md#operator-traffic).

## HUD validation

Windows x86-64 tests used isolated world copies, local test identities and
loopback sockets. A probe inspected the graphical client's HUD table while the
server console granted and revoked OP. Each pass required the personal table
before authorization, the added server section with OP, and its removal after
revocation. Java 8 builds also required a second authorized snapshot.

| Build | OP on QUIC | OP on Keel TCP | LAN host, Keel guest | LAN host, vanilla TCP guest |
|---|---|---|---|---|
| 1.7.10 Forge | Pass | Pass | Pass | Pass |
| 1.12.2 Forge | Pass | Pass | Pass | Pass |
| 1.16.5 Fabric | Pass | Pass | Pass | Pass |
| 1.16.5 Forge | Pass | Pass | Pass | — |
| 1.20.1 Fabric | Pass | Pass | — | — |
| 1.20.1 Forge | Pass | Pass | — | — |
| 1.20.1 NeoForge | Pass (1) | Pass (1) | — | — |
| 1.21.1 Fabric | Pass | Pass | — | — |
| 1.21.1 Forge | Pass | Pass | — | — |
| 1.21.1 NeoForge | Pass | Pass | — | — |
| 26.2 Fabric | Pass | Pass | — | — |
| 26.3 Fabric | Pass | Pass | — | — |
| 26.4 Fabric | Pass | Pass | — | — |
| 26.4 NeoForge | Pass | Pass | — | — |

A dash means the scenario was outside this test run.

(1) On NeoForge 47.1.106 the early loading window failed twice in FML's memory
display before login. Both transports passed with `earlyWindowControl=false`
in the isolated client. This setting was specific to the test environment.

The LAN test used real integrated servers and separate graphical clients.
It bound a loopback endpoint and set Minecraft's published flag or port in
the test process. It checked a private world, an empty published world, one
guest with traffic in both directions and zero guests with totals retained
after disconnect. This exercised the host display without LAN discovery,
the publication button or an external port mapping.

All four Java 8 clients listed above stayed on the personal table when given OP over
vanilla TCP. On Forge 1.7.10, Forge 1.12.2 and Fabric 1.16.5, clients also
joined older servers that lacked the feed. Both QUIC and Keel TCP kept the
personal table visible without adding a server section.
