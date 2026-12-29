# Diagnostics and measurement

[Configuration](configuration.md) · [Benchmark results](benchmarks/README.md) · [Architecture](architecture.md)

## Java 8 builds

On 1.7.10, 1.12.2 and 1.16.5, check the launcher or server console.
Forge 1.7.10 also writes `logs/fml-client-latest.log`; Forge 1.12.2 and both
1.16.5 builds write `logs/latest.log`. Some FML log filters omit mod messages.

Look for `QUIC connected to`, `Keel TCP Zstd connected to` (Forge 1.7.10 and
1.12.2) or `Keel TCP connected to` (1.16.5) at login. On older Forge connections,
`Keel TCP terrain connected to` means terrain reuse with Minecraft compression. A server-list
ping can open a separate connection. After disconnecting, search for `stream bytes`
to confirm the transport and the total bytes sent and received at that endpoint.
The line starts with `QUIC`, `Keel TCP` or `Vanilla TCP`. Connections under
16 KiB in both directions combined are omitted. The counters include framing
and exclude transport overhead. Recording packet contents requires explicit opt-in.

F3 includes Keel in the game's debug text. The HUD, commands and packet traces
below work on Java 8. Chunk counters refer to transformed packets: a 1.7.10 bulk
packet can cover several chunks, while 1.16.5 sends terrain and light separately.
Batch feedback and acknowledgement timings are unavailable before 1.20.2.

## Live statistics

Press **F3** after joining to check the active connection. Toggle the traffic HUD
with `F3` + `K`. The personal section refreshes once a second and shows a rolling five-second
rate. Session totals include traffic while hidden. You can rebind `K` under
Miscellaneous, or under Debug on 1.21.11 through 26.4.1.

The table compares the estimated vanilla stream with the measured stream. Download
and upload rates use binary byte units per second. Bandwidth combines both directions
in decimal megabits per second. The last three rows count bytes since connection.
An orange negative percentage means the measured stream used more bytes. A dash
means the estimate is zero. Vanilla TCP shows measured values only. The F3 screen
temporarily hides the table and uses the same samples for its network statistics.

Server commands require permission level 2, except for recording, which requires level 4.

| Command | Use it to check |
|---|---|
| `/keel status` | Native library status, bound UDP ports, TCP upgrade setting and connection counts by transport. |
| `/keel stats` | Each player's transport, connection age, stream totals, average rates, QUIC path and cache statistics. |
| `/keel diagnose` | Server tick time, chunk delivery and stream processing together. Start here for stalls. |
| `/keel chunks` | Time to first encoded chunk, pending chunks, batch acknowledgements, cache hits and encoding times. |
| `/keel performance` | Time spent reading and writing stream batches and the QUIC send backlog. |
| `/keel payloads` | Mod channels ranked by uncompressed bytes across live connections, without recording contents. |
| `/keel packets sent` or `/keel packets received` | Largest packet types by uncompressed bytes since server startup, including closed connections. |
| `/keel trace status` | Whether [packet recording](#packet-traces) is active. |

### Operator traffic

On [all supported builds](support.md), a LAN host reads the integrated server's
immutable snapshot after opening the world to LAN. The server samples once per second. The host sees
only the server table because the local connection has no network traffic.
This requires no subscription or extra packets. Remote permissions still apply.

Remote operators see a second section on any Keel TCP or QUIC connection that
negotiated the feed. They need an entry in the server's OP list. Enabling commands
for all LAN guests does not grant access. If the section is missing, check the
transport with F3, confirm both peers have the feature and check the OP list.
Forge TCP on 1.7.10 and 1.12.2 also requires terrain caching on both sides.

The server counts remote sessions that join play, including their login bytes.
It keeps totals after disconnects and resets them on restart. The connection
count shows current Keel sessions out of all remote sessions. Received and
sent are from the server's perspective.

The server independently [samples vanilla traffic](#checking-the-hud-estimate)
for Keel connections. Unmodified TCP contributes its actual bytes to both
columns. Estimated savings equal total estimated vanilla bytes minus total
measured stream bytes, divided by the estimate for the percentage. This
includes the HUD records on the measured side. QUIC overhead is separate.

The server checks permissions once per second. Only subscribed operators
receive snapshots, initially on the next check and then about every five
seconds. Closing the HUD stops updates. Revoking OP clears the section on
the next check when the channel is writable. Including the packet ID, a toggle
uses 6 bytes, a snapshot 61 and a revocation 5. With the one-byte length these
become 7, 62 and 6 bytes before stream encoding, independent of player count.
Forge TCP with vanilla zlib adds its own packet compression framing.

#### Transfer cost per viewer

A local QUIC comparison used two runs with the order of the update intervals
reversed. Each run used a hidden baseline and two nominal 20-second windows
with the same background traffic (100 four-byte server messages, 200 ms apart).
Snapshots used changing synthetic counters. The table shows mean increases
over the hidden baseline, excluding the toggles.

| Update interval | Extra stream | Extra UDP server to client | Extra UDP both ways |
|---|---:|---:|---:|
| 1 second | 33.0 B/s | 76.7 B/s | 117.4 B/s |
| 5 seconds | 5.9 B/s | 17.6 B/s | 28.7 B/s |

The five-second setting added about 101 KiB per hour in both directions
combined. Each toggle added 9 stream bytes and about 88 UDP bytes including
the reply. UDP counts include QUIC acknowledgements and exclude IP and UDP
headers. Packet coalescing, compression history and loss affect these numbers.

### Reading the counters

- **Direction:** `rx` means received and `tx` means sent at the reporting endpoint. Server `tx` corresponds to client downlink.
- **Packet bytes** are measured before compression. The F3 stream ratio compares stream bytes with uncompressed packet bytes.
- **Stream bytes** include framing. TCP counts bytes on the game connection, including login. QUIC counts the Keel hello and encoded frames. Compare these values across transports.
- **UDP bytes** include QUIC headers, acknowledgements and retransmissions, excluding IP and UDP headers. The HUD combines both directions on its UDP line. A packet declared lost may arrive later, so QUIC loss can exceed a simulator's configured rate.
- **Terrain savings** are calculated before Zstd and account for record and manifest costs. `disk` counts references, including repeated uses of the same entry. A high cache hit rate alone cannot predict final stream size.

### Diagnosing slow chunks

Check `/keel diagnose` while the problem is happening. High **tracking to ready** time
can include disk loads and terrain generation. **Ready to selection** measures how long
ready chunks wait for a batch. Both are sampled with 256 position slots; collisions
can discard samples. Batch acknowledgement times also include serialization, client
processing and tick scheduling. Compare them with RTT, server tick time and queued bytes.
The client's F3 reconstruction time excludes mesh generation and rendering.

Minecraft 1.20.1 and earlier have no batch acknowledgements. Check the time to first chunk
and the transformed chunk count instead. On Fabric 1.17–1.20.4, packet types without
a Keel name can appear under the loader's intermediary class name.

### Checking a loader build

Use an isolated world and a dedicated server bound to `127.0.0.1`. Install the
matching production JAR on both sides. Check `/keel status`, then join with a
graphical client and confirm the player's transport in `/keel stats`. Repeat
with `quic.enabled=false` on the client for **Keel TCP**,
then remove Keel from the client for **Vanilla TCP**. On 1.7.10 and 1.12.2
check for `Keel TCP Zstd` or `Keel TCP terrain` in the log to distinguish
streaming compression from terrain-only fallback. Restart the client between runs.

For a single player, compare the increase in `level_chunk_with_light` from
`/keel packets sent` with the current session's transformed count in
`/keel chunks`. The former includes closed sessions. The latter only counts
eligible chunks with a recognized layout. Include `bulk_chunk` on 1.7.10 and
`light_update` on 1.16.5 when comparing packet counts. Move outside the initial view and
check that more chunks arrive. On a return visit, use the same address, port,
profile and dimension to check disk reuse. The server counters measure encoding;
also check the client for disconnects and rendering errors.

## Checking the HUD estimate

The Keel stream counters are measured. On 1.7.10 the baseline counts serialized
bytes and framing, including the sender's original zlib size. For negotiated
bulk layers the client trace contains a local zlib stream with stored blocks.
Use the server trace for bandwidth comparisons. Compare inflated bytes, masks,
coordinates and the sky flag when validating a client trace. On newer
versions the vanilla comparison assumes a 256-byte
Minecraft compression threshold. The sampler counts small packets with their headers
and tries to compress the first two eligible packets per type and direction, then one
random packet per group of eight. It estimates the rest using a moving compression ratio.
Large, dissimilar mod payloads during login can skew the session total long after the
live rate settles. Negative savings mean the measured stream used more bytes than the estimate.

To measure actual savings without recording packet contents:

1. Use copies of the same world and player state. Keep the modpack, compression threshold, view distance, route and player count fixed.
2. Set both `quic.enabled=false` and `tcp.enabled=false` on both sides. Restart, join and verify **Vanilla TCP** in `/keel stats`.
3. Record client received and sent totals at the start and end of each interval. Separate login from ordinary play. Record chunk counts and activity alongside the totals.
4. Restore the normal settings, restart and repeat with **QUIC** or **Keel TCP**. Note whether a disk cache was available. To measure a return visit, reconnect normally with the same profile and address.
5. Divide each byte difference by the elapsed seconds. Calculate `100 × (1 − Keel rate / vanilla rate)`. Use the same direction and layer for both runs. Displayed counters are rounded.

For bidirectional savings, add the received and sent byte differences for each run
before dividing by its duration. The [ATM10 industrial base test](benchmarks/README.md#industrial-base-two-live-connections)
includes both counters. An [earlier test](benchmarks/README.md#checking-the-vanilla-baseline)
used a separate full Zlib calculation to check the HUD estimate.

## Packet traces

> [!CAUTION]
> A trace contains uncompressed game packets, including names, chat and private mod data.
> Record only with participant consent. Keep `.nttrace` files out of public issues and repositories.

`/keel trace start` records current and future server connections. Check `/keel trace status`
and use `/keel trace stop` when finished. To capture from startup on a test client or
server, set `trace.enabled=true` and restart. Restore `false` afterwards. Files go to
`keel/traces/` in the game directory. Recording stops at `trace.maxMegabytes` per file.

From `native/`, replace `FILE` with a trace path:

```sh
cargo run --release --locked -p keel-tools --bin keel-trace -- summary FILE
cargo run --release --locked -p keel-tools --bin keel-trace -- bench FILE --threshold 256 --levels 1,3,6 --window-log 22
```

`summary` groups packets by type. `bench` compares framed sizes and encoding throughput
for vanilla Zlib and Zstd variants. It preserves recorded batch boundaries; inbound read
boundaries only approximate sender flushes. The Rust tool omits Java terrain and play
transforms, so it cannot reproduce the full mod's creative flight replay by itself.

For uploads, compare the ordinary Keel row with `Keel compact uplink` in the
client's sent section. The latter runs a negotiated session and checks decoded
bytes after every flush. It excludes the hellos and includes the switch marker.
The server's received section uses read boundaries instead. For Java 8 defaults
use `--levels 6 --window-log 20`. On 1.7.10 use the raw row as the vanilla
reference because that protocol has no packet compression threshold.
See the [uplink replay](benchmarks/uplink.md) for examples.

## Weak-network simulator

Use an isolated test server on `127.0.0.1:25565`. Keep offline test accounts and the
simulator bound to loopback. From `native/`, start a proxy on port 25566:

```sh
cargo run --release --locked -p keel-tools --bin keel-netsim -- \
  --listen 127.0.0.1:25566 --upstream 127.0.0.1:25565 \
  --delay 40ms --bandwidth 2mbit --queue 256KiB --seed 11
```

Join `127.0.0.1:25566`. Delay applies in both directions, giving 80 ms of base RTT.
Use `--no-udp` for TCP only, `--no-tcp` for QUIC only, and `--shared-downlink` to put
multiple UDP flows behind one outgoing limit. `--jitter 4ms --loss 1%` adds jitter and
random UDP loss. TCP data is delayed during outages; the simulator cannot model TCP loss recovery.
Restart the proxy between trials. Run with `--help` for directional options.

### Recovery and migration

Add `--blackout 17s --blackout-every 26s` and join before the first interruption.
Look for `recovering` and then `resumed 1` in `/keel stats`. A successful recovery
preserves the connection age, produces a single login and delivers queued messages once.
RTT and MTU describe the current path. Transport counters sum attached paths.

Run the corresponding loopback tests from `native/`:

```sh
cargo test --locked -p keel-tools --test weak_network quic_survives
cargo test --locked -p keel-tools --test weak_network resumes_after
cargo test --locked -p keel-core route_changes
```

## Headless chunk load probe

Use a disposable **Fabric 1.21.1** server with `server-ip=127.0.0.1`, `online-mode=false`,
view distance 7, simulation distance 4 and `network-compression-threshold=256`.
Start the proxy above. From the repository root, choose one command per trial:

```sh
# Vanilla TCP, Keel TCP, then QUIC
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249 -PprobeVanilla=true
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249 -PprobeTcp=true
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249
```

The probe defaults to port 25566 and a player named `KeelProbe`. It requests nine chunks
per tick, times the first position packet through the target chunk, sends play pings
every 100 ms and drains outstanding replies. Check `decoded`, `coords`, `chunk_bytes`
and `content` before comparing loads. Add `rx` and `tx` for combined stream traffic.

| Additional Gradle options | Purpose |
|---|---|
| `-PprobePort=25565` | Connect directly to the local server. |
| `-PprobeCacheDir=build/probe-terrain -PprobeRounds=2` | Compare a fresh directory with a second login by the same Keel player. Check `disk` on the second run. |
| `-PprobePlayers=16` | Connect numbered players and release configuration acknowledgements together. Allow enough server slots and use matching spawn positions. |
| `-PprobePlayers=2 -PprobePlaySeconds=20 -PprobeConfig=build/off.properties -PprobeSecondConfig=build/on.properties` | Compare QUIC clients after loading. Create the files with `compression.play=false` and `compression.play=true` respectively. Match ticks, counts and checksums. |
| `-PprobeFlight=true` | Run a single QUIC flight probe. Check terrain arrival before entering each chunk; this excludes rendering. |
| `-PprobeActions=true` | Include interaction probes during loading. |

For server CPU and heap samples, enable `enable-jmx-monitoring=true`, restart and
pass `-PprobeServerPid=PID` with the Minecraft process ID from `jcmd -l`. This starts
the local management agent and requests GC before and after the load. Use it only on
a test server. Heap deltas exclude native allocations and direct buffers; they do not
measure peak process memory.
