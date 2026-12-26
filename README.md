<div align="center">

<img src="docs/keel.svg" width="128" height="128" alt="Keel">

# Keel

**QUIC transport for Minecraft multiplayer.**

[![CI](https://github.com/TechCat-Team/Keel/actions/workflows/ci.yml/badge.svg)](https://github.com/TechCat-Team/Keel/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

English · [简体中文](README.zh-CN.md)

</div>

> [!WARNING]
> Keel is an early alpha. Fabric builds target Minecraft 1.21.1 and 26.3.
> An experimental NeoForge build is available for Minecraft 1.21.1.
> For 26.3, use Java 25 and Fabric Loader 0.20.1 or newer on both ends.
> QUIC and Keel TCP use streaming zstd before Minecraft's login encryption.
> Unmodified peers retain vanilla TCP compression and encryption.

## Trying QUIC

Install the mod on both ends. Allow UDP on the Minecraft TCP port and join as
usual. The server logs `QUIC accepted from` and the client logs `QUIC connected to`.
A server-list ping can also open a QUIC stream. To verify gameplay, match the
server's accepted address and port to the player's login log.

- QUIC starts first. After `connect.tcpDelayMillis` (default 250 ms), TCP
  races a pending QUIC handshake. A QUIC failure starts TCP immediately.
  Only the first ready transport starts Minecraft. Set the delay to 0 to
  start both together or to the QUIC timeout to wait for QUIC first.
- If TCP wins, `tcp.enabled=true` (default) negotiates **Keel TCP** during
  login when both peers have the mod and native library. It needs only the
  normal game TCP port. A vanilla client declines the query; a vanilla server
  never asks. The query costs one round trip plus server tick scheduling.
  Use `quic.enabled=false` to test TCP only. Set `tcp.enabled=false` on
  either side to skip the upgrade, not to close the TCP listener. Proxies
  that parse Minecraft packets need explicit support; use vanilla TCP there.
- A live QUIC connection can migrate
  within one IP family. After a QUIC idle timeout (8 s by default) or stateless
  reset, Keel allows up to 15 s to restore the stream on a new connection.
  The HUD shows recovery in progress and briefly confirms success.
  F3 and `/keel stats` show `recovering` or `resumed N`.
- The player stays in the world during recovery. Timeouts and queue limits
  still apply. Exiting the game, a kick or server restart ends the session.
  See [recovery limits](docs/architecture.md#session-recovery).
- Unmodified clients still use the original TCP listener.
- On NeoForge dedicated servers with `advertiseDedicatedServerToLan=true`, a
  loopback-only listener (e.g. `server-ip=127.0.0.1`) sends discovery notices
  only to the local machine. Other bindings keep NeoForge's LAN multicast.
- Hold `F3` and press `K`, or press `\` by itself, to toggle the traffic HUD.
  On Macs with system function keys, try `Fn+F3+K`. Rebind the standalone
  key in Miscellaneous. The HUD, F3 statistics and controls follow the game
  language (Simplified Chinese or English). F1 hides the HUD; local worlds
  show a status line instead of remote traffic statistics.
  Rebind the second key under Controls > Key Binds (Debug on 26.3, Miscellaneous
  on 1.21.1). On 26.3 the first key follows the game's debug modifier.
  Rates use a rolling five-second average refreshed every second. Session totals
  include traffic while hidden. The client samples packets to estimate vanilla
  zlib framing at the default 256-byte threshold and compares it with measured
  Keel stream bytes. Large mod syncs during login can skew the estimate and
  the session total. [Check the baseline](docs/measurement.md#checking-the-hud-estimate)
  with a vanilla TCP run. Negative savings mean extra bytes. Separate UDP payload
  figures include QUIC overhead and retransmissions, not IP/UDP headers.
  Keel TCP shows stream savings without UDP counters. Vanilla TCP shows measured traffic only.
- Press F3 to see the transport, RTT, loss and traffic rates. Operators can use
  `/keel status` for native availability, bound UDP ports and connection counts,
  or `/keel stats`, `/keel packets` and `/keel trace`. See
  [Measuring network behaviour](docs/measurement.md).
- `/keel diagnose`, `/keel chunks` and `/keel performance` show live queue,
  acknowledgement and codec timings. `/keel payloads` ranks mod channels by
  uncompressed traffic without recording their contents.
- In `config/keel.properties`, set `quic.enabled=false` to disable QUIC or
  change `connect.quicTimeoutMillis` to tune the deadline. Set `quic.port` on
  both ends to use a separate UDP port. The default `0` follows the TCP port.
- `quic.resumeGraceSeconds` sets the local recovery budget from 0 to 15 seconds
  (default 15). Set it to 0 to disable recovery and local replay storage.
  Both ends must still be available for recovery to succeed.
- `compression.play=true` enables [lossless entity and light updates](docs/measurement.md#play-traffic)
  when both peers agree. Movement, rotation, velocity, teleport and standalone
  light updates keep their original order and frequency. With compatible peers,
  Keel also indexes repeated small clientbound custom payload headers when
  channel order varies. No mod registry or extra batching delay is needed.
  Setting it to `false`
  on either endpoint disables this feature independently of chunk caching.
- `payloadCache.channels` is empty by default. To reuse large **public** mod
  data, explicitly list trusted channel IDs on both ends, e.g.
  `payloadCache.channels=example:public_recipes,example:public_tags`. Requires
  `compression.play`. Clients may store up to 512 KiB of payload per snapshot
  in `.keel/terrain/public/` and report content IDs to the server. Never list
  personal, secret or player-specific channels. Clear the setting to opt out.
- `chunkCache.enabled=true` enables [chunk deduplication](docs/architecture.md#chunk-deduplication)
  when both ends support it. Set it to `false` on either end to opt out.
  `chunkCache.retention=true` allows up to 10 MiB of session payload per side
  per connection and [compact revisit records](docs/measurement.md#revisit-and-payload-replay).
  Disabling retention on either end keeps the 8 MiB format.
  Vanilla still unloads chunks normally.
  On a miss, Keel predicts nearby palette indices and light levels in
  [new terrain](docs/measurement.md#cold-grid-replay). The unreleased grid
  format changed. **Update both ends together.**
  F3 and `/keel stats` show range hits, snapshot references, patch counts, savings before
  zstd and session cache bytes.
- `chunkCache.delta=true` enables [sparse terrain updates](docs/measurement.md#terrain-revisits)
  when the client has a matching base. Each QUIC or Keel TCP listener retains up to
  32 MiB of terrain and light payload, including [shared spatial encodings](docs/measurement.md#concurrent-chunk-loads).
  Players receiving identical ranges can reuse the same bytes without sharing
  their dictionary IDs. Set this to `false` on the server to disable the
  history, spatial reuse and patch transmission.
- `chunkCache.persistent=true` stores terrain and light ranges under
  `.keel/terrain/` on the client. Up to eight snapshots hold 16 MiB of data
  each. Spare slots preserve ranges from earlier visits. The client
  records coarse locations locally. Once it receives nearby terrain, it
  sends up to 32 KiB of range identifiers for the area to that server.
  `chunkCache.regionalOffers=true` lets peers split this budget across up to
  four offers as players travel. Dimensions use separate disk snapshots.
  Set `chunkCache.persistent=false` to disable terrain storage and sharing. Delete the directory
  while the game is closed to clear existing snapshots.
- `chunks.prioritize=true` keeps nearby chunks first. At speed, the server
  prioritizes terrain along the player's travel direction, even when looking
  sideways. The server [paces batches](docs/measurement.md#play-latency-during-chunk-loading)
  using the QUIC congestion window, RTT and recent compressed sizes.
  When several players load terrain over BBR, the server shares the byte
  budget across active senders and responds to [queueing delay](docs/measurement.md#multiplayer-chunk-loads).
  Recovery and backpressure pause new QUIC batches. Keel TCP limits outstanding
  batches using vanilla acknowledgements and Netty writability.
- On QUIC and Keel TCP, `chunks.interactionAware=true` reserves room for play
  traffic after attacks, block actions, item use and inventory clicks. For
  `chunks.interactionHoldMillis=500`, the server uses a soft queue target
  (`chunks.targetQueueMillis=40`). [Keel TCP](docs/measurement.md#tcp-interaction-replay)
  trims terrain batches when acknowledgements fall behind the login round trip.
  `chunks.flightDeferral=true` briefly [defers receding terrain](docs/flight.md)
  during steady flight. Both policies require `chunks.prioritize=true`.
- `chunkCache.heightmaps=true` negotiates [lossless heightmap prediction](docs/terrain-codecs.md).
  For bandwidth-limited QUIC terrain, set `compression.adaptive=true` on **both** ends
  to try [adaptive zstd](docs/adaptive-compression.md). It costs additional CPU
  and memory and requires chunk caching, server pacing and server level 3.
- New configurations use `quic.congestion=bbr`. With `chunks.prioritize=true`,
  the server limits terrain bytes as RTT rises to keep play packets moving.
  Existing settings are preserved. Set `quic.congestion=bbr` on the server
  and restart to try it on an existing world. `cubic` and `newreno` remain
  available. Compare [chunk load times, play ping and UDP traffic](docs/measurement.md#comparing-congestion-controllers).
- Each end controls its outgoing zstd level with `compression.level` (default 3)
  and window with `compression.windowLog` (22, or 4 MiB). Keep this at or below
  the other end's `compression.maxPeerWindowLog` (24, or 16 MiB) to avoid fallback.

## Supported platforms

| Minecraft | Fabric | Forge | NeoForge |
|-----------|:------:|:-----:|:--------:|
| 26.3      | alpha  |       |          |
| 1.21.1    | 🚧     |       | experimental |
| 1.20.1    | planned| planned |        |
| 1.16.5 / 1.18.2 | planned | planned | |
| 1.7.10 / 1.12.2 |  | planned |       |

On each machine, install the jar matching the Minecraft version and mod loader.
Each release jar includes the same [12 native targets](docs/native-bundles.md)
for 64-bit JVMs:

| Platform | Architectures |
|---|---|
| Windows, macOS, Linux (musl) | x86_64, ARM64 |
| Linux (glibc) | x86_64, ARM64, RISC-V 64, LoongArch64 |
| Android (Java Edition launcher) | ARM64 |
| FreeBSD | x86_64 |

These are compiled JNI targets, not a guarantee that a particular launcher,
JVM or Minecraft version runs on every platform. Android support is
experimental. The jar packs libraries by CPU. On a cache miss Keel
streams the matching archive and writes only the JVM's library to disk.
Subsequent starts verify the cached file without decompressing it. No
download is required. If loading fails, Minecraft uses vanilla TCP.
On Windows, allow inbound UDP on the game port in the server firewall and check
the server log for `QUIC listening on udp/` after restarting.

## Building

Requirements: a JDK (Gradle downloads JDK 25 for itself) and a stable
[Rust toolchain](https://rustup.rs).

```sh
./gradlew build            # native library, Java modules and the mod jars
./gradlew :platform:modern:26.3-fabric:build  # only the 26.3 Fabric target
cd native && cargo test    # Rust unit and loopback tests
```

Development builds include only the host library and write to
`platform/modern/versions/<version>/build/libs/`. For distribution, run the
**Cross-platform jars** workflow or [set up the cross compilers](docs/native-bundles.md)
on macOS and build one jar per Minecraft version and loader in `build/bundles/`:

```sh
./gradlew build collectModJars -Pkeel.natives=release
```

## Documentation

- [Architecture](docs/architecture.md): how the layers fit together
- [Wire protocol](docs/protocol.md): handshake, frames and security notes
- [Measuring network behaviour](docs/measurement.md): statistics, packet traces and
  the weak-network simulator
- [Contributing](CONTRIBUTING.md)

## License

Licensed under the [MIT License](LICENSE).
