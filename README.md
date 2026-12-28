<div align="center">

<img src="docs/keel.svg" width="112" height="112" alt="Keel">

# Keel

**Use less bandwidth, load terrain faster and keep Minecraft: Java Edition responsive on lossy connections.**

[Benchmarks](#benchmarks) · [Installation](#installation) · [Releases](https://github.com/TechCat-Team/Keel/releases) · [Version support](#version-and-protocol-support) · [Configuration](docs/configuration.md) · [简体中文](README.zh-CN.md)

</div>

Keel compresses packets together, reuses terrain you've visited and sends nearby chunks first. View distance and game rules stay the same. On QUIC, Keel can also restore your session after a short outage.

## Benchmarks

**Keel used about 1/33 of the vanilla download at an ATM10 industrial base.** Both clients received 84,600 block entity updates in 90 seconds. Vanilla downloaded 25.82 MiB and Keel downloaded just 0.78 MiB.

![Vanilla versus Keel defaults. ATM10 downlink fell from 293.77 to 8.90 KiB/s. At 2 Mbps with cached terrain, P95 ping fell from 1,917 to 184 ms during loading and 249 chunks loaded in 1.82 instead of 5.31 seconds.](docs/benchmarks/highlights.svg)

The [ATM10 base](#bandwidth-in-all-the-mods-10) figures come from two earlier live sessions. The [new Fabric 1.21.1 tests](docs/benchmarks/README.md#fabric-1211-simulated-links) simulated 2 Mbps with an 80 ms round trip. The chart shows medians of nine runs per mode with cached terrain over QUIC, Keel's default first choice.

- **First visit.** Loading 249 chunks used **41.2% fewer bytes** in both directions combined and took **3.00 s** instead of 5.31 s. A return visit saved **77.5%** of the vanilla traffic.
- **TCP-only tunnel.** On the [same link](docs/benchmarks/README.md#tcp-only-hosting), reloading those chunks took **2.01 s** and used **77.0% fewer bytes** than vanilla.
- **[3% packet loss](#packet-loss).** On a 1 Mbps downlink with 180 ms base RTT, QUIC cut the time to load 249 chunks by **66.2%** and P95 in-game ping during loading by **93.6%** versus vanilla TCP.
- **32 simultaneous joins.** With 249 chunks per player, total traffic fell from 47.52 MiB to **26.19 MiB** and the server used **55.7% less CPU time** during login and loading.

[Server load](#multiplayer-performance) · [All tests and data](docs/benchmarks/README.md) · [Measure your server](docs/measurement.md)

## Installation

**Development branch.** This page describes the current source tree. Check the release notes for features available in a published build.

1. Choose the [JAR for your game and loader](#version-and-protocol-support). Install the same Keel version in `mods/` on both the client and server. For LAN play, install it on the host and each guest who wants to use Keel.
2. Keep the game's TCP port open. For QUIC, also allow UDP on the same port (usually `25565`) in the firewall and port forwarding rules. A TCP-only tunnel can still carry Keel TCP.
3. Restart both sides and join. Press **F3** to check the connection and **F3 + K** or `\` to toggle the traffic HUD.

## Version and protocol support

The JAR suffix identifies the game and loader, for example `+1.21.1-fabric.jar`. Use 64-bit Java. A dash means no build is available. All NeoForge builds are experimental.

| Minecraft | Protocol | Java | Fabric Loader | Forge | NeoForge |
|---|---:|---:|---|---|---|
| 1.7.10 | 5 | 8 | — | 10.13.4.1614 | — |
| 1.12.1 | 338 | 8 | — | 14.22.1.2485 | — |
| 1.12.2 | 340 | 8 | — | 14.23.5.2864 | — |
| 1.16.5 | 754 | 8 | ≥ 0.17.3 | 36.2.42 | — |
| 1.20.1 | 763 | 17 | ≥ 0.15.0 | ≥ 47.4.23, < 48 | 47.1.106 |
| 1.21.1 | 767 | 21 | ≥ 0.15.0 | ≥ 52.1.22, < 53 | ≥ 21.1.215, < 21.2 |
| 26.2 | 776 | 25 | ≥ 0.20.1 | — | — |
| 26.3 | 777 | 25 | ≥ 0.20.1 | — | — |
| 26.4 | 778 | 25 | ≥ 0.20.1 | — | 26.4.0.34-beta |

Keel does not translate between game versions. Release JARs bundle [native libraries for 12 platforms](docs/native-bundles.md#runtime-requirements). Local builds include the host library by default. See [features and limits by protocol](docs/support.md).

## Which connection am I using?

Check F3 in the world. Server operators can also run `/keel stats` to see each player's connection.

| Connection | Minecraft | Features |
|---|---|---|
| QUIC | All builds | UDP, streaming Zstd, compact uploads, terrain reuse, entity compression and session recovery |
| Keel TCP | 1.16.5 and later | Streaming Zstd, compact uploads, terrain reuse and entity compression |
| Keel TCP | 1.7.10, 1.12.1 and 1.12.2 | Terrain reuse with vanilla framing and compression. Both peers need `tcp.enabled` and `chunkCache.enabled` |
| Vanilla TCP | All builds | Standard networking when only one side has Keel or neither upgrade is available. Other mods may still require matching installations |

By default, all enhanced connections prioritize nearby chunks. On 1.21.1, 26.2, 26.3 and 26.4, Keel also uses vanilla chunk batch acknowledgements (ACKs) to pace delivery. It predicts flight direction and can defer chunks about to leave view behind the player for up to ten ticks.

**Session recovery** requires QUIC. After a timeout or reset, Keel tries to restore the session for up to 15 seconds by default. Your player stays in the world and can take damage. Quitting, kicks and server restarts end the session.

### Traffic HUD

- **Players** see five-second average rates and session totals. Enhanced connections compare measured bytes with a vanilla estimate. An orange negative value means traffic exceeded the estimate during that interval. Small packets and mod synchronization can have this effect.
- **LAN hosts** see local server totals after opening the world to LAN. The table refreshes once per second and counts remote players, including guests without Keel.
- **Remote operators** see server totals about every five seconds while the HUD is open if both peers support the feed. Enabling commands for all LAN guests does not grant access.

The server table shows how many remote players use Keel, bandwidth, bytes received and sent, and estimated savings. Totals include disconnected players until the server stops. See [measurement rules and permissions](docs/measurement.md#operator-traffic).

## Bandwidth in All the Mods 10

Machines at an ATM10 5.3 base send similar updates over and over. Vanilla compresses each packet separately. Keel reuses patterns across packets. Even in a new world with fewer repeats, Keel cut the recorded download nearly in half.

| Scenario | Method | Vanilla Zlib | Keel | Reduction |
|---|---|---:|---:|---:|
| Industrial base, login through 150 s | Two live runs | 52.90 MiB | 7.91 MiB | **85.04%** |
| ↳ Steady operation, last 90 s | Two live runs | 293.77 KiB/s | 8.90 KiB/s | **96.97%** |
| New world, full 98 s session | Same-packet replay | 21.91 MiB | 11.12 MiB | **49.25%** |
| ↳ Creative flight, 25 s | Same-packet replay | 4.90 MiB | 1.86 MiB | **62.04%** |

<p align="center">
  <img src="docs/benchmarks/atm10-hud.jpg" width="540" alt="Keel traffic HUD in ATM10: 8.26 KiB/s measured download, 298 KiB/s estimated vanilla download"><br>
  <sub>In-game HUD from a separate session. The 97.2% figure compares five seconds of traffic with the estimated vanilla rate.</sub>
</p>

Tests used Minecraft 1.21.1 and NeoForge 21.1.215 with view and simulation distances of 10. Downlink measurements include application framing and exclude transport overhead. See [test conditions and simulated network results](docs/benchmarks/README.md).

## Packet loss

**On this link, Keel TCP loaded fastest at 0% and 1% loss. Keel QUIC loaded fastest at 3%, 5% and 10% loss.** QUIC had the lowest P95 play ping at every setting. At 3% loss, all three modes completed all five runs.

| At 3% loss | Vanilla TCP | Keel TCP | Keel QUIC |
|---|---:|---:|---:|
| Time to load 249 chunks | 22.32 s | 11.53 s | **7.53 s** |
| P95 play ping during loading | 8,881 ms | 2,841 ms | **571 ms** |

![Median load time and P95 play ping for vanilla TCP, Keel TCP and Keel QUIC at 0%, 1%, 3%, 5% and 10% configured loss. At 10%, all five vanilla runs timed out.](docs/benchmarks/netem.svg)

We used Linux `tc netem` on NeoForge 1.21.1 with 1 Mbps down, 256 Kbps up and 180 ms base RTT. Both directions used the indicated loss probability. Each mode ran five times per setting without disk reuse. Timing starts at the first player position packet and ends at chunk 249, excluding negotiation and rendering.

Each point is the median of completed runs. Vanilla timed out once at 5% loss and in all five runs at 10%, so its line ends at 5%. Both Keel modes finished all 25 runs each. [Exact values, timeouts and all 75 trials](docs/benchmarks/README.md#packet-loss-on-linux)

## Multiplayer performance

On copies of the same Fabric 1.21.1 world, 32 clients each received the same 249 chunks with no client disk cache. Across **7,968 chunk deliveries**, Keel transferred **21.33 MiB less** with a load time difference of just 17 ms.

| 32 concurrent players | Vanilla | Keel default | Change |
|---|---:|---:|---:|
| Bidirectional traffic | 47.52 MiB | 26.19 MiB | **−44.9%** |
| Server CPU time during join | 6.89 s | 3.05 s | **−55.7%** |
| Time until everyone loaded | 1.478 s | 1.495 s | +17 ms |
| Mean server tick during loading | 5.94 ms | 7.36 ms | +1.4 ms |
| Server working set while online | 1,947.8 MiB | 2,131.9 MiB | +184.1 MiB |

This test used `668ee74` with headless clients on loopback in a separate process. Keel used default settings over QUIC. Each row averages two runs per mode after warmup. CPU time adds up work across server threads. Tick time measures the game loop. **All 420 sampled Keel ticks stayed under 50 ms** during loading and movement. The longest took 12.55 ms. We sampled the process working set after movement with everyone still connected. See [8, 16 and 32 players with per-run data](docs/benchmarks/multiplayer.md#transport-comparison).

### More benchmarks

- After a [10-second simulated UDP outage](docs/benchmarks/p16.md#java-8-outage-recheck), all five Java 8 builds resumed the same QUIC session and completed a teleport without another login.
- In a [32-player Fabric 1.21.1 test](docs/benchmarks/multiplayer.md#concurrent-quic-joins), Keel's updated QUIC scheduler cut load time from 1.84 s to 1.54 s on loopback. Mean tick time rose from 6.49 to 7.29 ms. Keel drops this extra allowance when mean tick time reaches 35 ms.
- [Compact uploads](docs/benchmarks/uplink.md) reduced upload bytes by 32.0–56.2% compared with previous Keel framing in eight same-packet replays across four versions.
- Across 16 recordings, [terrain optimizations](docs/benchmarks/p16.md) reduced encoding time by 13.4–24.0% and decoding time by 16.2–21.5%. Sender dictionary arrays used 24.5–40 KiB less per connection.

## Configuration and privacy

Keel creates `config/keel.properties` on first launch. Restart after editing. See [common setups](docs/configuration.md#common-setups) for TCP-only hosting, a separate UDP port, proxies and cache settings.

Keep `online-mode=true` on public servers. Keel retains Minecraft login encryption. The temporary QUIC certificate cannot authenticate a server on its own. See [security details](docs/protocol.md#security).

Terrain caching is enabled by default. Clients can send identifiers for cached terrain to the server. Only opt in to mod payload caching for trusted public data. Keep packet recordings private. See [storage and privacy](docs/configuration.md#storage-and-privacy).

## Help and reference

- [Configuration and troubleshooting](docs/configuration.md) · [Commands and measurements](docs/measurement.md) · [Known issues](CHANGELOG.md#known-issues)
- [Changelog](CHANGELOG.md) · [Report a bug](https://github.com/TechCat-Team/Keel/issues/new/choose) · [Report a security issue privately](SECURITY.md)
- [Build and contribute](CONTRIBUTING.md) · [Architecture](docs/architecture.md) · [Wire protocol](docs/protocol.md) · [MIT license](LICENSE)
