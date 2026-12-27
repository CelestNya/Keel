<div align="center">

<img src="docs/keel.svg" width="112" height="112" alt="Keel">

# Keel

**Network compression and connection recovery for Minecraft: Java Edition.**

[Releases](https://github.com/TechCat-Team/Keel/releases) · [Configuration](docs/configuration.md) · [Benchmarks](docs/benchmarks/README.md) · [简体中文](README.zh-CN.md)

</div>

Keel uses QUIC or enhanced TCP to compress traffic across packets and reuse terrain data when you revisit an area.
The server prioritizes nearby chunks. On versions with chunk batch acknowledgements, it also leaves room for actions
like placing blocks and opening containers. Your view distance and game rules stay the same.

**293.77 → 8.90 KiB/s** · At an ATM10 industrial base, Keel used about **1/33** of the vanilla downlink data over [90 seconds of steady operation](#bandwidth-in-all-the-mods-10).

<p align="center">
  <img src="docs/benchmarks/atm10-hud.jpg" width="540" alt="Keel traffic HUD in ATM10: 8.26 KiB/s measured download, 298 KiB/s estimated vanilla download"><br>
  <sub>In-game HUD from a separate session. The 97.2% figure compares five seconds of traffic with the estimated vanilla rate.</sub>
</p>

## Installation

Choose one JAR for each machine by **Minecraft version and mod loader**. Use a 64-bit JVM.

| Minecraft | Loader | Java | JAR suffix |
|---|---|---:|---|
| 1.7.10 | Forge 10.13.4.1614 | 8 | `+1.7.10-forge.jar` |
| 1.12.1 | Forge 14.22.1.2485 | 8 | `+1.12.1-forge.jar` |
| 1.12.2 | Forge 14.23.5.2864 | 8 | `+1.12.2-forge.jar` |
| 1.16.5 | Fabric Loader ≥ 0.17.3 | 8 | `+1.16.5-fabric.jar` |
| 1.16.5 | Forge 36.2.42 | 8 | `+1.16.5-forge.jar` |
| 1.20.1 | Fabric Loader ≥ 0.15.0 | 17 | `+1.20.1-fabric.jar` |
| 1.20.1 | Forge 47.4.23 or newer 47.x | 17 | `+1.20.1-forge.jar` |
| 1.20.1 | NeoForge 47.1.106 (experimental) | 17 | `+1.20.1-neoforge.jar` |
| 1.21.1 | Fabric Loader ≥ 0.15.0 | 21 | `+1.21.1-fabric.jar` |
| 1.21.1 | Forge 52.1.22 or newer 52.x | 21 | `+1.21.1-forge.jar` |
| 1.21.1 | NeoForge ≥ 21.1.215 and < 21.2 (experimental) | 21 | `+1.21.1-neoforge.jar` |
| 26.2 | Fabric Loader ≥ 0.20.1 | 25 | `+26.2-fabric.jar` |
| 26.3 | Fabric Loader ≥ 0.20.1 | 25 | `+26.3-fabric.jar` |
| 26.4 | Fabric Loader ≥ 0.20.1 | 25 | `+26.4-fabric.jar` |
| 26.4 | NeoForge 26.4.0.34-beta (experimental) | 25 | `+26.4-neoforge.jar` |

1. Download the matching JAR from [Releases](https://github.com/TechCat-Team/Keel/releases) and put it in `mods/` on **both the client and server**. Use the same Keel version on both.
2. Keep the normal TCP port open. For QUIC, allow UDP on the same port (usually `25565`) in the server firewall and any port forwarding rules.
3. Restart both sides and join as usual. Press **F3** in the world to check the transport. Server operators can run `/keel stats`.

Release JARs bundle [native libraries for 12 targets](docs/native-bundles.md#runtime-requirements). No separate native download is needed.

**Java 8 builds:** All five support QUIC, terrain reuse, entity updates, chunk prioritization, the traffic HUD, commands and packet traces. On Forge 1.7.10 and 1.12.x, two compatible peers can reuse terrain over TCP while keeping Minecraft framing and compression. Both 1.16.5 builds support streaming Zstd over TCP. See [Java 8 diagnostics](docs/measurement.md#java-8-builds).

Java 8 builds default to Zstd level 6 with a 1 MiB window. Existing settings are preserved. If you tested an earlier build, check `chunkCache.enabled` and `compression.play` on both sides.

**[P1.6 measurements](docs/benchmarks/p16.md) · Unreleased.** Replaying the same packets against the previous build reduced downlink stream bytes by 36.85% on Forge 1.7.10 and 2.47% on GT New Horizons 2.8.4. Bulk terrain encoding trades extra CPU time for bandwidth. The measurements cover these recordings only.

A [follow-up replay](docs/benchmarks/p16.md#follow-up-on-all-15-targets) against `453b50a` covered all 15 targets and GTNH. Terrain encoding took 13.4–24.0% less time and decoding took 16.2–21.5% less. Sender dictionary arrays used 24.5–40 KiB less per connection. Compressed stream bytes matched on each trace. These figures cover the terrain codec and index arrays only.

All five Fabric 26.2 recordings produced matching streams with LAN Fix 2, `453b50a` and this test build. Terrain reuse cut downlink bytes by 0.87% and 1.09% on two GTNH TCP recordings with identical packet input per pair, excluding the registration marker and uplink offers.

On 1.7.10 a server tick could remove a connection before Netty finished opening it. Keel now registers it after activation. This fixed a login timeout reproduced on both QUIC and TCP in GT New Horizons.

On 1.20.1 and earlier, Keel prioritizes nearby chunks. Pacing based on chunk batch acknowledgements and flight deferral require a newer supported game version. In a [simulated 10-second outage](docs/benchmarks/README.md#java-8-simulated-outage), all five Java 8 builds resumed the original session and completed a teleport.

## Which connection am I using?

| Connection | What to expect |
|---|---|
| **QUIC** | Streaming Zstd over UDP and recovery after short outages. |
| **Keel TCP** | Terrain reuse on Forge 1.7.10 and 1.12.x. Streaming Zstd on 1.16.5 and later. |
| **Vanilla TCP** | Normal Minecraft networking when either side lacks Keel or its native library, or both enhancements are disabled. |

The client tries QUIC first. After 250 ms, TCP starts in parallel and the first ready connection handles login.
On 1.7.10 the client closes the pending QUIC attempt before starting TCP. Other mods may still require matching installations.

- **Traffic HUD:** Press `F3` + `K` or `\`. All versions show download, upload, combined bandwidth and session totals. Green indicates savings and orange indicates extra traffic. Rates cover the last five seconds. The sampled vanilla baseline can read high during mod synchronization. Press `F3` for cache, decoding and QUIC details.
- **Open to LAN on 1.20.1 and later** shows the host a server-wide table that refreshes locally every second. It counts remote players only.
- **Operators on 1.20.1 and later** also see server bandwidth, traffic and estimated savings since startup. Both ends need a compatible Keel connection. The [server section](docs/measurement.md#operator-traffic) updates every five seconds while visible.
- **Recovery:** QUIC can try to restore a session for up to 15 seconds after a timeout or reset. Your player remains in the world and can take damage. Quitting, kicks and server restarts end the session.
- **Security:** Keep `online-mode=true` on public servers. Keel retains Minecraft login encryption. QUIC's temporary certificate does not establish server identity. [Security details](docs/protocol.md#security)

## Bandwidth in All the Mods 10

We tested ATM10 5.3 on Minecraft 1.21.1 with NeoForge 21.1.215 and Java 21.0.6.
One player and a dedicated server ran on the same Windows 11 PC (AMD Ryzen 9 9950X, 96 GB RAM).
The server's view and simulation distances were both 10 chunks.
The table compares **downstream application data**, including framing and excluding transport overhead.

| Scenario | Method | Vanilla Zlib | Keel | Reduction |
|---|---|---:|---:|---:|
| Industrial base, login through 150 s | Two live runs | 52.90 MiB | 7.91 MiB | **85.04%** |
| ↳ Steady operation, last 90 s | Two live runs | 293.77 KiB/s | 8.90 KiB/s | **96.97%** |
| New world, full 98 s session | Same-packet replay | 21.91 MiB | 11.12 MiB | **49.25%** |
| ↳ Creative flight, 25 s | Same-packet replay | 4.90 MiB | 1.86 MiB | **62.04%** |

During steady operation, each run delivered **84,600 block entity updates** and no full chunks.
Downlink savings exceeded **96.5% in all 18 consecutive five-second intervals**.
Repeated machine updates compress particularly well. Exploring new terrain produces a different mix of packets.
See [test conditions, byte counts and simulated network results](docs/benchmarks/README.md).

## Help and reference

- [Configuration and troubleshooting](docs/configuration.md) · [Commands and measurements](docs/measurement.md)
- [Changelog](CHANGELOG.md) · [Report a bug](https://github.com/TechCat-Team/Keel/issues/new/choose) · [Report a security issue privately](SECURITY.md)
- [Build and contribute](CONTRIBUTING.md) · [Architecture](docs/architecture.md) · [Wire protocol](docs/protocol.md) · [MIT license](LICENSE)
