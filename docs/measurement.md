# Measuring network behaviour

Keel's optimizations are judged by measurements, not guesses. This page covers
the three tools: live statistics in the game, packet traces with an offline
benchmark, and a weak-network simulator.

## Live statistics

Every remote connection (QUIC or TCP) is measured on three layers:

| Layer | Meaning | Where |
|-------|---------|-------|
| packets | Uncompressed packet bytes per packet type, before vanilla compression | `/keel packets` |
| stream | Keel hello and encoded frames on QUIC, actual TCP bytes including login on either TCP path | F3, `/keel stats` |
| transport | QUIC only: RTT, loss, congestion window, path MTU and UDP bytes | F3, `/keel stats` |

**Client.** The F3 screen shows connection statistics while connected to a server.

```
Keel QUIC: rx 61.2 KiB/s tx 2.1 KiB/s | rx stream ratio 21.5% | REC
QUIC rtt 112.4 ms (min 102.9) loss 3.17% cwnd 2.84 KiB mtu 1452 | udp rx 70.3 KiB/s tx 4.0 KiB/s
```

The stream ratio compares received stream bytes with uncompressed packet bytes.
`REC` appears while a trace is recorded.

**Server.** Operators (permission level 2) can use:

- `/keel status`: native library availability, bound UDP ports, TCP upgrade setting and counts by transport. A bound port does not establish remote reachability.
- `/keel stats`: per player, the transport, the connection age, stream totals and average rates, plus QUIC path statistics.
- `/keel payloads`: largest live custom payload channels by combined uncompressed bytes, plus negotiated block reuse and offer costs. The server keeps up to 128 distinct names per connection and merges the rest into `<other>`. No packet contents are recorded by this command.
- `/keel chunks`: first outgoing chunk time since connection open, pending count, batch ACK times, client demand, conditional budget cuts, range reuse and transform wall time. The server samples tracking-request to readiness and readiness to selection with 256 position slots. Collisions can discard samples. The first interval includes loading or generation as needed. Batch times start at selection and include serialization, client processing and server tick alignment. They do not isolate generation or client rendering. Client F3 shows local chunk reconstruction time.
- `/keel performance`: stream read/write counts and wall times, and QUIC send backlog. Writes include preparing transport output. Reads end after the session decoder, before Minecraft dispatch. Both use local wall time, not thread CPU.
- `/keel diagnose`: both chunk and performance reports alongside the server's mean tick time. Compare rising ACK times with transport RTT, backlog and tick time before attributing a stall.
- `/keel packets [sent|received]`: the packet types with the most uncompressed bytes since startup, across all connections.

QUIC counts a packet as lost when it is declared lost, including spurious
declarations, so its loss rate can exceed the rate a simulator was set to.

## Checking the HUD estimate

The HUD measures Keel stream bytes. For the vanilla comparison it counts
small packets with their frame headers and samples packets of at least
256 bytes after login compression starts. For each packet type and direction
it tries the first two and one random packet per subsequent group of eight.
A background worker compresses samples separately with zlib. Other packets
use a moving average of framed bytes divided by original bytes. A burst of
large, dissimilar `custom_payload` packets can skew the estimate during
login. This error carries into the session total even after the five-second
rate settles. Different server compression settings also affect the comparison.

To check the baseline, disable both `quic.enabled` and `tcp.enabled` for
the test, restart and confirm `Vanilla TCP` in `/keel status`. With the same
world, player position and view distance, measure the change in cumulative
received bytes over a fixed interval. Repeat with Keel enabled, separating
login from play. For each run divide bytes by elapsed seconds, then calculate
`100 * (1 - Keel rate / vanilla rate)`. Record chunk counts and activity so
that changes in workload are visible. Compare stream bytes on both sides;
the separate UDP figure includes QUIC transport overhead.

## NeoForge LAN discovery check

1. On a dual-stack host, run a NeoForge dedicated server with Keel,
   `server-ip=127.0.0.1` and `advertiseDedicatedServerToLan=true`. Use a
   non-default game port to detect accidental hard-coding.
2. Open Multiplayer on the same machine with the client's usual network
   preferences (including `-Djava.net.preferIPv6Addresses=system` on Windows).
   Check that the discovered room resolves to `127.0.0.1` and the selected
   port. Join via the discovered entry and verify the destination in the
   client log. A server-list status ping alone does not verify login.
3. Repeat with advertising off. Reopen Multiplayer to discard old entries.
   The room should disappear and direct connections should still work.

## Measuring chunk deduplication

After the first eligible chunk, F3 and `/keel stats` report the fraction of
semantic ranges sent by reference, the number resolved from the login
snapshot (`disk`), patch counts (`deltas`), manifest bytes, savings before
framing and zstd, and FIFO payload. Savings subtract both chunk record
overhead and the upload
manifest, including its marker. They can be negative. The disk
counter counts references, including repeated uses of one snapshot entry.

For a cold/warm comparison, use a fresh test game directory, join a server,
visit the test area, disconnect normally and rejoin with the same profile.
Compare downlink and uplink separately. A manifest adds up to 32 KiB of
range IDs on the uplink. A high hit rate on identical light layers can
produce little additional bandwidth saving after compression.

Compare the same route in two fresh sessions, first with
`chunkCache.enabled=false` and then with the default. Include a return trip
after enough chunk traffic to exceed the zstd window. Keep view distance,
movement speed, world state and compression settings fixed. Check packet
totals for comparable workloads, then compare stream bytes and UDP totals.
Zstd already compresses repeated bytes, so hit rate alone cannot predict
bandwidth savings. The Rust `keel-trace bench` command models the baseline
without the optional Java packet transform.

## Concurrent chunk loads

Use a disposable offline 1.21.1 server bound to loopback. Enable
`enable-jmx-monitoring=true`, set `max-players` high enough and restart.
Use `jcmd -l` to find the Minecraft server JVM (not Gradle). Supply its PID
only on a test server: the probe starts the JDK local management agent and
requests GC before and after the measurement. No remote JMX port is needed.
Omit `probeServerPid` to skip attachment and both GC requests.

```sh
./gradlew :java:netty:chunkLoadProbe -PprobePlayers=20 -PprobeChunks=249 \
  -PprobeTcp=true -PprobePort=25752 -PprobeServerPid="${SERVER_PID:?set SERVER_PID first}"
```

Omit `probeTcp` for QUIC. Use existing test players at the same location;
set `spawnRadius` to zero for new players and check that saved positions
agree. Reject runs with differing `coords`, `chunk_bytes` or `content`.
The test holds configuration ACKs until all clients are ready. `server_ms`
and process `cpu_ms` cover the release through the last drained load ping.
CPU sums all server JVM threads, including native work, not client CPU.
`heap_delta` is the change in used Java heap in bytes across the two GC
requests, before disconnect. It excludes native memory, direct buffers and
already resident history. It is neither peak RSS nor an allocation count.
Use a JVM honoring explicit GC. `mspt_p95` uses changed slots in Minecraft's
100-tick `tickTimes` ring. A full ring can omit earlier ticks; equal values
in a reused slot are indistinguishable. Check `tick_samples`.

### Local shared-spawn results

Compared server `527abbf` with shared terrain arrays and spatial results,
using the same instrumented probe, default codecs, view 7, simulation 4,
nine chunks per batch, loopback on a single 8-core Apple Silicon machine.
Each server started fresh, warmed up with ten TCP and ten QUIC clients,
then ran TCP at 1, 5 and 10 players before repeating TCP 20, QUIC 10,
TCP 50 three times. New connections, no disk offers, **warm listener history**.
All players received 249 distinct chunks (8,376,369 bytes, coordinates
hash -1294698952, content hash -1147461416). [Trial data](benchmarks/shared-spawn-1.21.1.csv).
Each column is a separate median of three runs, before / after. Load is the
slowest client from position to chunk 249. Stream is mean bidirectional
application bytes per player including login, not a wire bill.

| Transport / players | Server CPU ms | Heap delta MiB | P95 MSPT | Last load ms | Stream B/player |
|---|---:|---:|---:|---:|---:|
| Keel TCP 20 | 4,344 / 1,128 | 166.7 / 22.2 | 21.93 / 10.26 | 1,590 / 1,458 | 677,341 / 677,252 |
| Keel TCP 50 | 11,575 / 3,654 | 419.2 / 57.8 | 42.54 / 32.91 | 3,798 / 2,539 | 678,774 / 678,786 |
| QUIC 10 | 2,213 / 734 | 82.1 / 12.5 | 5.85 / 4.71 | 1,599 / 1,593 | 676,971 / 676,968 |

QUIC UDP payload averaged 718,378 / 718,486 B per player (median run).
The change saves server work, not bandwidth. In one separate **cold** start
with 50 TCP clients the new server used 9,549 CPU ms, 85.8 MiB additional
heap and 53.84 ms P95 tick time. The warmed result is not a startup bound.

In a separate single-threaded 26.3 encoder replay, five independent sessions
processed each of 265 captured chunks in turn, starting with empty history.
With identical positions, median CPU time over three trials was 602 / 137 ms.
Shifting X by 4,000 chunks per session to prevent sharing gave 601 / 589 ms;
the listener held 16.20 / 17.33 MiB of payload. Do not expect a speedup on
disjoint terrain. Both workloads produced byte-identical records before and
after the change. This replay excludes zstd, transport and chunk generation.

### Cold join allocation

Restart the 1.21.1 test server before **each** measurement above, then
release 50 Keel TCP players at the same saved position without a warmup,
disk offers, actions or network shaping. Each received the same 249 chunks
as the shared-spawn test. Compared `1bda4f2` against the compact FIFO index
with TCP interaction detection idle. Values below are three fresh processes
in run order; CPU is cumulative across threads, not a utilization peak.

| Version | CPU ms | Heap delta bytes | Server elapsed ms | P95 MSPT |
|---|---|---|---|---|
| Before | 9168, 8968, 8552 | 87876496, 86198224, 87535024 | 3022, 4491, 2871 | 48.732, 100.625, 54.494 |
| After | 8630, 7979, 7540 | 80376912, 80671592, 78401096 | 3657, 2471, 3012 | 108.425, 61.965, 71.528 |

Median CPU fell 11.0% and additional heap fell 8.2%. The index reserves
more metadata up front for small dictionaries. Median P95 tick time **rose**
from 54.49 to 71.53 ms in these noisy runs; this is not a fix for tick spikes.
Staggering the first batches and imposing a global slow-tick cap were both
discarded because they increased completion time.

### TCP interaction replay

Add `-PprobeActions=true -PprobeTcp=true` to a single-player protocol 767
load probe. Every second ping (about 200 ms) sends a STOP action without
a START at the origin on the isolated test world, up to 127 sequences.
`ack95_ms` includes all cumulative block-change ACKs, including replies
after the last chunk. It measures the acknowledgement path, not a successful
world edit. Compare `chunks.interactionAware=false` and `true` on the server.

Local 1.21.1, 249 identical chunks, nine per batch, fresh TCP-only
`keel-netsim` proxy per login, 256 KiB queues, no added loss or jitter.
Medians of three runs per setting with the previous ACK-only scheduler
and then the interaction scheduler, before the FIFO index change.

| Mbit/s / RTT | Action P95 ms | Ping P95 ms | Load ms | Bidirectional stream B |
|---|---:|---:|---:|---:|
| 2 / 80 ms | 517 / 237 | 506 / 225 | 2646 / 2722 | 676710 / 678004 |
| 100 / 10 ms | 38 / 35 | 14 / 17 | 1347 / 1391 | 676296 / 676268 |

At 2 Mbit/s this traded 76 ms of loading and 0.2% extra stream bytes for
lower interaction latency. Each run had only 13-14 weak-link actions or
seven fast-link actions, so P95 is the maximum. One fast-link run with
the scheduler reached 238 ms. Results do not imply a latency guarantee.

### Reconnect and memory checks

Use `-PprobeRounds=12 -PprobePlayers=4 -PprobeActions=true` with the
concurrent probe above. Each round creates fresh connections in the same
client JVM. After disconnect the probe waits one second, requests GC and
samples heap and direct buffer pool bytes after 200 ms. Server sampling
requires `probeServerPid`. Run both transports against one test server.
In 12 rounds each of Keel TCP and QUIC all 96 logins matched the reference
249 chunks. Server direct memory reached 67,347,326 B by TCP round four,
stayed there through round twelve and ended QUIC at 67,343,230 B. Client
direct memory stayed at 16,793,601 B for TCP and 25,182,209 B for QUIC.

A separate 605 s macOS arm64 JDK 21 loopback soak used one persistent
connection per transport plus 604 short pairs per transport, alternating
which side closed. It replayed 96 captured chunks from each layout plus
random bidirectional payloads with 192 MiB heap, 64 MiB direct memory and
one Netty direct arena. All 46,604 chunk deliveries and 74,452 total frames
passed byte/order checks. All 4,235 Java-owned native handles were zero
after closure. At 20 post-GC samples 30 seconds apart, direct memory was
4,227,073 B and open descriptors stayed at 28. After event loop shutdown
the pool held one 4 MiB arena chunk with zero active allocations. After
12 s idle RSS was 91,248 KiB versus 94,224 KiB at startup. This checks
normal close and churn, not every Rust allocation, abrupt network loss or
multi-day operation. Direct buffer pool bytes are not total native memory.

## Terrain revisits

The [individual runs](benchmarks/terrain-1.21.1.csv) use a local Fabric
1.21.1 dedicated server, BBR, view distance 7, simulation distance 4 and
a headless QUIC client requesting nine chunks per tick. Counters include
login and both directions up to the final sample, including the cache
manifest, QUIC overhead and ACKs. UDP payload excludes IP and UDP headers.
No loss or delay was injected. Values are medians of three runs per
setting, apart from the single cold flight used to populate each cache.

| Scenario | Previous UDP bytes | Updated UDP bytes | Change |
|---|---:|---:|---:|
| Cold login, 249 chunks | 842,617 | 842,054 | −0.07% |
| Unchanged rejoin | 649,520 | 339,065 | −47.80% |
| Rejoin after 192 block edits | 651,809 | 345,155 | −47.05% |
| Repeated 320-block flight including login | 1,429,757 | 826,157 | −42.22% |

The static control used the packet path from `5e9e6c3`. Restore a copy
of the same first-login snapshot before each rejoin. For the edit test,
start from identical worlds and change one block at each of Y −22, 22
and 56 at local x and z 7 in each of 64 central chunks while the client
is away. Keep the server running between visits. With the larger snapshot
but `chunkCache.delta=false`, the median was 361,642 bytes. Enabling
deltas saved a further 4.56% and patched a median of 55 ranges. Static
content checks matched across builds for each scenario. Cold login took
1,381 ms in both builds. The unchanged rejoin uplink rose from 21,616 to
46,118 UDP bytes as the ID list grew. A slow uplink can delay its benefit.

To measure flight, prepare a creative player with a clear level path
160 blocks east and a complete initial view of 249 chunks. Use one client
against an isolated offline test world with flight allowed. Run once
to seed the cache, then repeat with fresh copies of that directory.

```sh
./gradlew :java:netty:chunkLoadProbe -PprobePort=25565 -PprobeChunks=249 \
  -PprobeCacheDir=build/flight-cache -PprobeFlight=true
```

After the initial view and ping replies, the probe waits 500 ms, moves
two blocks every 50 ms and pauses 1.5 seconds at the turn and at the end.
Position corrections fail the run. Load time and ping metrics cover only
initial loading. Byte totals include the route. Compare `decoded`, `distinct`,
`coords`, `chunk_bytes` and `content`. The last field hashes per-coordinate
CRC32 sequences in coordinate order to tolerate different delivery orders.

The flight pair used two copies of a pre-generated world. The control
ran the previous client selection, manifest and storage classes with
server deltas disabled. Each paired run matched on all five checks,
including 589 deliveries at 419 positions and 19,256,822 decoded bytes.
The cold runs used 1,821,143 and 1,819,555 UDP bytes respectively.
Repeated flights had no patches, so the savings came from exact reuse.
These runs measure transport traffic on a specific route. They do not
measure client rendering or establish savings for new terrain.

### Earlier 512-entry replay example

A 449-chunk server capture was replayed twice through separate sessions
with the original outbound batch boundaries, zstd level 3 and a 4 MiB
window. Only the selected snapshot crossed the login boundary. Each
reconstructed packet was compared byte for byte. The totals below include
the compressed downlink and the incremental framed manifest upload.
They exclude unrelated uplink, handshakes and UDP overhead.

| Replay | Downlink (B) | Manifest (B) | Combined (B) |
| --- | ---: | ---: | ---: |
| Cold session | 2,863,883 | 0 | 2,863,883 |
| Warm, recency alone | 2,549,836 | 16,405 | 2,566,241 |
| Warm, variety and recency, eager offer | 2,282,831 | 8,211 | 2,291,042 |
| Warm, regional offer | 2,285,644 | 8,211 | 2,293,855 |

This route was also used to tune selection. The regional replay applied
the offer immediately after the first chunk. Waiting cost 2,813 bytes on
this route. Live links can have several batches in flight before the
offer arrives. To check the location filter, keep a copy of the first
snapshot, move the test player far outside the original view and restore
the snapshot while disconnected. Compare the manifest counter on rejoin.

In a separate local Fabric test at 2 Mbit/s and 40 ms delay each way, an
immediate rejoin at the original spawn sent 8,197 bytes before framing and
resolved 507 references by the end of the probe. Logging the same player
in roughly 5,700 blocks away with the original area's cache sent zero
manifest bytes. A later rejoin there with a new local snapshot on a lossy
link resolved only 24 references. Proximity cannot guarantee a useful hit
rate.

## Play traffic

Use two offline probe players at the same position on a local 1.21.1
server with `compression.play=true`. Keep the world, tracking distances,
view, player settings and congestion control fixed. Set the chunk target
to the complete initial view. A second configuration applies to even
players. Swap the two files on alternate trials.

```sh
mkdir -p build
printf 'compression.play=false\n' > build/off.properties
printf 'compression.play=true\n' > build/on.properties
./gradlew :java:netty:chunkLoadProbe -PprobePlayers=2 -PprobePort=25565 \
  -PprobeChunks=249 -PprobePlaySeconds=20 \
  -PprobeConfig=build/off.properties -PprobeSecondConfig=build/on.properties
```

The probe drains all load pings before arming the observers. The next
server time update starts a measurement lasting 20 game ticks per requested
second. Check negotiated `play`, equal `from` and `ticks`, zero new chunks
and matching packet counts, original bytes and CRC32 across the six entity
types and standalone light packets. Stream and transport counters cover
**all** traffic in the interval. The read containing a time update can also
include adjacent packets. UDP counts include QUIC overhead, acknowledgements
and retransmissions, excluding IP and UDP headers.

### Local paired run

Two headless clients watched animals moving in a 45 × 45 pen and glowstone
switching every six ticks, including near the edge of the view. Fabric
1.21.1, loopback, BBR, view 7, simulation 4, 249 initial chunks, no
artificial loss. Both clients used the same terrain cache settings.
[All six pairs](benchmarks/play-1.21.1.csv) are retained. Trials 1 and 4
had different entity counts and are excluded from the matched totals.
The other four pairs cover 1,600 ticks, 30,323 entity updates and 1,334
light updates per setting, with 8,454,479 raw bytes per setting and
matching checksums per pair.

| Traffic in matched windows | Play off, bytes | Play on, bytes | Change |
|---|---:|---:|---:|
| Clientbound Keel stream | 306,876 | 237,718 | −22.54% |
| UDP downlink | 379,248 | 309,526 | −18.38% |
| UDP uplink | 58,661 | 58,681 | +0.03% |
| UDP both ways | 437,909 | 368,207 | −15.92% |

Across all six pairs the UDP reduction was 18.28% downstream and 15.84%
both ways. These results cover a stationary observer in an active scene.
They do not measure rendering, public Internet paths or exploration.

### Recorded gameplay

A separate offline check used a private 263.4-second server trace from
actual play. It replayed 122,554 clientbound packets, excluding the
TCP-only compression negotiation, at their recorded flush boundaries.
Every restored packet was compared byte for byte with its original.
Both Keel runs used cold terrain history, streaming zstd level 3 and
window log 22. Counts include Minecraft and Keel framing and exclude
transport overhead. The vanilla estimate uses zlib level 6 per packet
at threshold 256. The recording also informed the choice of vector widths.

| Replay | Clientbound stream bytes |
|---|---:|
| Vanilla TCP model | 3,425,878 |
| Keel with play compression off | 2,078,907 |
| Entity only | 1,962,662 |
| Light only | 2,073,966 |
| Both enabled | 1,957,854 |

Both transforms saved 5.82% over the preceding Keel path for this trace,
or 13.71% excluding batches containing full chunks (874,817 to 754,912
bytes). The entity transform covered 112,283 packets. Of 328 light
packets, 327 had eligible layers. Standalone lighting contributed only a
small part of the overall savings after zstd. These are workload-specific
stream figures. The native `keel-trace bench` alone does not run the Java
packet transforms.

### Revisit and payload replay

On the 263.4-second recording above, replaying 122,554 packets with heightmap
prediction, sparse deltas, no disk offer and the recorded flush boundaries gave
1,947,183 stream bytes with the 8 MiB FIFO. Both 10 and 12 MiB gave 1,770,966
bytes. With 10 MiB and compact exact revisits the result was 1,767,623 bytes
(-9.22%). The trace contained no play-stage custom payloads. This is a different
baseline from the earlier play comparison.

Separate loopback QUIC replays used fresh connections, default level 3, no
injected loss, no disk offer and three runs per setting in AB/BA/AB order.
The table reports median client UDP payload received through the last packet,
including the handshake. Every decoded packet was compared with its input.
Terrain-only runs flushed every nine packets. The 26.3 sample used a synthetic
return leg over the same 265 recorded packets; its dictionary already fit in
8 MiB, so only the shorter references helped.

| Input | Previous bytes | Updated bytes | Change |
|---|---:|---:|---:|
| 449 recorded 1.21.1 chunks | 1,207,951 | 1,025,212 | -15.13% |
| 265 recorded 26.3 chunks plus reverse | 866,993 | 857,965 | -1.04% |
| Synthetic: 16 channels, 4-byte bodies | 180,376 | 161,546 | -10.44% |
| Synthetic: 128 channels, 16-byte bodies | 422,092 | 360,882 | -14.50% |

For each synthetic run, send 16,384 clientbound packets in batches of 16.
Use Java `Random(91)` to choose channel `k` with `nextInt(channelCount)`, then
fill the body with `nextBytes`. Use packet ID 21 and UTF-8 channel name
`examplemod{k/8}:machine_state_update_{k}` (integer division). Only payload
packets were present, so disabling play compression isolates the index.
`PayloadIndexTest` also checks regular channel order, where forcing short
headers can make zstd less effective. These figures do not measure a live
modpack, public network, server tick cost or client rendering.

### Cold grid replay

Use the first full packet per distinct coordinate, in recorded order, from
the 26.3 spawn capture and the 1.21.1 gameplay capture. Start each run with
empty dictionaries and no disk offer. Compare the previous grid model with
the row-aware block and light model, keeping heightmaps, retention, sparse
deltas and zstd 3 (4 MiB window) fixed. Verify every reconstructed packet
byte for byte. The vanilla column models independent zlib level 6 packets
at threshold 256 including framing. Stream sizes exclude handshakes.

| Sample | Vanilla B | Previous B (2 / 9 per batch) | Updated B (2 / 9) | vs vanilla at 9 |
|---|---:|---:|---:|---:|
| 26.3, 265 chunks | 1,241,592 | 821,687 / 816,349 | 683,831 / 679,696 | -45.26% |
| 1.21.1, 325 chunks | 1,462,595 | 979,379 / 973,016 | 815,759 / 810,843 | -44.56% |

With groups of nine over loopback QUIC, median UDP downlink over three
fresh connections per variant including handshake went from 842,738 to
702,958 B and 1,003,141 to 837,257 B respectively. For 26.3, median Java
layout plus encode time across three warmed runs increased from 114 to
124 ms for 265 chunks; decode rose from 106 to 139 ms. These timings
exclude zstd and transport. The complete 122,554-packet gameplay replay
above went from 1,767,623 to 1,605,001 stream bytes. These samples were
also used to choose predictors; they do not estimate other worlds or FPS.

### Native grid replay

Compared the Java spatial codec from `c905b01` against the release Rust
implementation on Apple Silicon. Used the two cold samples above, Netty
4.1.97.Final, direct packet buffers and fresh session dictionaries and
listener history per pass. Times are median current-thread CPU milliseconds
for the entire sample over seven passes after five warmups in separate JVMs.
Encode includes layout parsing, chunk encoding, VarInt framing and streaming
zstd level 3 (4 MiB, nine packets per write). Decode includes decompression,
frame splitting, dictionary reconstruction and CRC verification. Both include
JNI and buffer copies. Handshakes, network I/O, final byte comparisons,
world generation and rendering are outside the timed regions.

| Sample | JDK | Encode Java / Rust ms | Decode Java / Rust ms | Stream B, both |
|---|---:|---:|---:|---:|
| 26.3, 265 chunks | 25 | 126.50 / 93.25 | 146.02 / 92.27 | 679,696 |
| 1.21.1, 325 chunks | 21 | 152.61 / 114.03 | 174.51 / 112.14 | 810,843 |

Compared all 590 encoded records and the complete compressed streams byte
for byte, then checked every reconstructed packet against its input. The
change targets CPU time, not bandwidth. These are local codec results, not
server tick times or predictions for other processors. `PaletteCodecTest`
pins the old encoder's checksums for all four widths and four light patterns
without bundling private captures or maintaining two implementations.

## Measuring flight scheduling

Use a pre-generated route with the same view distance and client chunk
budget in each run. Fly both ways, looking across the route. Record the
first decoded packet time for each chunk and the first movement update
inside that chunk on the same client clock. Subtract arrival time from
entry time. Positive values measure how early terrain bytes were available.
This excludes mesh construction and rendering. Report missing chunks and
exclude the initial view and runs with server position corrections.

In a local Fabric 1.21.1 test, a headless client moved three blocks per
update about every 50 ms, with a view distance of seven and a target of
two chunks per tick. The two legs each covered 336 blocks. For the 13
centerline chunks beyond the starting view in each direction (26 total),
median lead time increased from 1,116 ms with view-only ranking to 1,611 ms
with motion prediction. All 26 arrived before entry under both policies.
These timings measure scheduling headroom on this route. They do not
predict rendering performance or terrain generation speed.

## Play latency during chunk loading

The opt-in `chunkLoadProbe` task runs a headless protocol 767 client on
loopback. It uses the actual Keel channel, native QUIC and chunk decoder.
Use a dedicated offline Fabric 1.21.1 test server bound to 127.0.0.1 with
view distance 7, simulation distance 4 and default Keel settings. Start
the server first. For the example below, its port is 25565.

Run the proxy in another terminal, then run the probe from the repository
root. The proxy accepts only UDP in this test. The probe fails on a TCP
fallback or a missing chunk cache.

```sh
# Proxy
cd native
cargo run --locked -p keel-tools --bin keel-netsim -- \
  --listen 127.0.0.1:25566 --upstream 127.0.0.1:25565 --no-tcp \
  --delay 40ms --bandwidth 2mbit --queue 48KiB --seed 21 --loss 1% --jitter 4ms

# Separate terminal, repository root
./gradlew :java:netty:chunkLoadProbe -PprobePort=25566
```

The probe requests nine chunks per tick, starts a timer at the first player
position packet and sends play ping requests every 100 ms until it decodes
160 chunk packets. It waits for all corresponding pong replies, including
ones queued behind later terrain. `decoded` includes those extra chunks.
Loading time stops at packet 160. The client keeps the session dictionary
and starts without a disk snapshot.

### Local Fabric results

The server used a normal world with seed 74103, a fixed player position
and CUBIC. A warm-up login populated the spawn area. The reference server
was commit `31d9eeb` with motion ranking enabled. Each row reports the
median of three runs per server, including the median of the per-run ping
percentiles. Restart the proxy per run. Seeds 11–13 omitted loss and jitter,
and 21–23 included both. Delay, bandwidth and queue settings applied in
each direction. Both profiles allow queue drops.

| Added loss and jitter | Pacing | Ping P50 (ms) | Ping P95 (ms) | 160 chunks (ms) |
| --- | --- | ---: | ---: | ---: |
| None | Off | 1,615 | 1,843 | 3,672 |
| None | On | 224 | 548 | 3,715 |
| 1%, 0–4 ms | Off | 2,053 | 3,241 | 5,135 |
| 1%, 0–4 ms | On | 210 | 380 | 5,307 |

Pacing reduced time spent waiting behind terrain. Median loading time
increased by 43 ms and 172 ms respectively. These measurements include
game protocol processing and stream queueing on a locally shaped link.
They exclude rendering. Small samples, world state, scheduling and packet
loss patterns limit comparisons with public servers.

## Packet traces

A trace records every uncompressed packet of a connection, with the points where
Minecraft flushed its output. It shows where the bytes go, and it can be replayed
through other encodings without having to play again.

Start recording with one of:

- `/keel trace start` (permission level 4) records every current and future
  server connection until `/keel trace stop`. Use `/keel trace status` to check.
- `trace.enabled=true` in `config/keel.properties` records every remote
  connection from startup, on clients and servers alike.

Files are written to `<game dir>/keel/traces/`. Recording stops when a file reaches
`trace.maxMegabytes` (default 512).

> [!CAUTION]
> Traces contain everything sent over the connection, including chat messages and
> player names. Treat them as private data.

Analyse them with `keel-trace`:

```sh
cd native
cargo run --release -p keel-tools --bin keel-trace -- summary ../run/keel/traces/*.nttrace
cargo run --release -p keel-tools --bin keel-trace -- bench TRACE [--threshold 256] [--levels 1,3,6] [--window-log 22]
```

`summary` lists packet counts and bytes per type. `bench` encodes each direction
in several ways and reports the size and encoder throughput of each:

| Encoding | What it models |
|----------|----------------|
| `raw` | Vanilla framing without compression |
| `vanilla zlib` | Vanilla: each packet at or above the threshold is zlib-compressed on its own (level 6) |
| `Keel` | Streaming zstd with the 16-byte RAW bypass. Replay preserves recorded batch boundaries and cannot reconstruct event-loop timing. |
| `zstd stream` | Baseline: one zstd stream per direction, flushed per batch, using the real `keel-core` codec. Results are verified by decoding. |
| `vanilla + zstd stream` | A zstd stream on top of vanilla compression |
| `zstd per packet` | zstd without shared context, as a reference |

The figures are Minecraft stream bytes. QUIC, TLS, TCP and IP overhead is not
included. Batches of received packets end at each completed read, which only
approximates the sender's flushes. The trace format is documented in
`java/netty/.../TraceWriter.java`.

## Weak-network simulator

`keel-netsim` forwards UDP and TCP on one port to an upstream server, like a
Keel server does. It can add delay, jitter, random UDP loss, a bandwidth limit
with a tail-drop queue, and periodic outages:

```sh
cd native
cargo run --release -p keel-tools --bin keel-netsim -- \
    --listen 127.0.0.1:25566 --upstream 127.0.0.1:25565 \
    --delay 50ms --jitter 10ms --loss 1% --down-bandwidth 10mbit
```

Then join `127.0.0.1:25566`. Link options apply to both directions. Prefix an
option with `up-` (client to server) or `down-` (server to client) to set one
direction only. The RTT equals the sum of both one-way delays. `--blackout 5s
--blackout-every 60s` simulates tunnels and lifts. Run it with `--help` to see all
options.

On TCP the simulator never drops data. It cannot simulate loss there, and during
an outage it holds data back instead. Timers have about 1 ms resolution.

The same simulator powers `native/crates/keel-tools/tests/weak_network.rs`. Those
tests run QUIC through loss, delay, outages and a bandwidth limit on every CI run.

## Recovery and migration

Run these checks from the `native/` directory.

```sh
cargo test --locked -p keel-tools --test weak_network quic_survives -- --nocapture
cargo test --locked -p keel-core route_changes
```

The blackout test sends a 64 KiB echo into a 3 s outage. Timing starts
when the simulator restores the path and ends at the last echoed byte.
Five local runs at each keepalive interval gave the following results.

| Inactivity interval | Median recovery | Slowest recovery |
|---|---:|---:|
| 5 s | 2.34 s | 3.60 s |
| 500 ms | 0.69 s | 3.73 s |

These measurements are sensitive to retransmission timing. They do not
guarantee subsecond recovery. The migration test injects source IP changes
and a missing route while exercising real UDP port changes on loopback.
A physical handoff between networks still requires separate testing.

### Replacing a failed transport

Run `cargo test --locked -p keel-tools --test weak_network resumes_after`
from `native/`. The test forces two physical timeouts while sending data
larger than the send window, checks ordered byte equivalence, and verifies
that the server acceptor ran once. The test shortens the timeout for CI.

For a manual test, use the simulator command above with
`--blackout 17s --blackout-every 26s` and join before the first interruption
at 9 s. In the console run `keel stats` near the end of the outage and again
after recovery. Look for `recovering`, then `resumed 1`, increasing connection
age, a single login and continued game traffic. A console chat message sent
during the interruption should appear once after recovery. QUIC counters sum
the attached paths. RTT and MTU describe the current path. Failed dial attempts
are outside the attached-path counters.

## Comparing congestion controllers

The controller comparisons below predate spatial palette coding.

### Fabric chunk loads

Two local Fabric 1.21.1 servers started from copies of the same world
(seed 74103) with the player at X 4048.5, Z 4096.5. Both used view distance
7, simulation distance 4 and chunk pacing. Each pair ran concurrently
through separate loopback proxies with the same seed. Both endpoints of
each connection selected the same controller. After a warm-up login,
the headless probe requested nine chunks per tick and waited for all 249
distinct chunks in the static view. Each run reconstructed about 8.36 MB
of chunk packets. The world continued ticking between logins. On the
original 3% loss profile both clients failed to connect on seed 53 before
gameplay. Both comparisons use seeds 51, 52 and 54 for that profile.

To repeat, follow [the play ping setup](#play-latency-during-chunk-loading).
Set `quic.congestion` to `cubic` or `bbr` in the test server configuration,
leave `quic.port=0` and restart the server. Pass the same properties file
to the probe. The path below is relative to the repository root.

```sh
./gradlew :java:netty:chunkLoadProbe -PprobePort=25566 -PprobeChunks=249 \
  -PprobeConfig=run/config/keel.properties
```

Restart the proxy for each login. Give both directions the listed rate,
queue size, half the base RTT as delay and uniform jitter from zero to the
listed maximum. Stop the proxy with Ctrl+C about 400 ms after the probe
exits. Sum the final **UDP input** bytes in both directions. These include
handshake traffic, acknowledgements, play pings, retransmissions and
packets dropped by the simulator. They exclude IP and UDP headers. The
comparison measures traffic per completed load. Peak sending rates can
differ even when byte totals match.

Each row reports medians across three seeds. Paired columns show CUBIC
first and BBR second. The delta compares median byte totals. Drops count
downlink queue overflow separately from the configured random loss.

#### BBR with a terrain byte budget

The first six profiles repeat the earlier comparison with fresh measurements
for both controllers. The last three extend the range to 1–50 Mbit/s.
The server used `chunks.prioritize=true` throughout. Only BBR uses the
additional [terrain budget](architecture.md#scheduling).

| Mbit/s | RTT ms | Jitter ms / loss | Queue KiB | Seeds | CUBIC B | BBR B | Delta | Load ms | Play P95 ms | Queue drops |
| ---: | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 20 | 50 | 0 / 0% | 96 | 41–43 | 1,345,312 | 1,348,123 | +0.21% | 1,561 / 1,563 | 73 / 77 | 0 / 0 |
| 20 | 50 | 5 / 1% | 96 | 31–33 | 1,370,604 | 1,379,883 | +0.68% | 4,517 / 1,657 | 306 / 158 | 0 / 0 |
| 5 | 120 | 6 / 3% | 64 | 51, 52, 54 | 1,402,814 | 1,416,800 | +1.00% | 14,498 / 3,033 | 687 / 462 | 0 / 5 |
| 2 | 80 | 0 / 0% | 48 | 11–13 | 1,368,639 | 1,359,011 | -0.70% | 5,347 / 5,585 | 401 / 156 | 10 / 0 |
| 2 | 80 | 4 / 1% | 48 | 21–23 | 1,371,778 | 1,381,551 | +0.71% | 7,381 / 6,203 | 358 / 230 | 0 / 0 |
| 2 | 80 | 4 / 1% | 256 | 21–23 | 1,371,363 | 1,379,088 | +0.56% | 7,801 / 6,184 | 369 / 227 | 0 / 0 |
| 1 | 120 | 2 / 0% | 32 | 71–73 | 1,361,963 | 1,386,305 | +1.79% | 10,707 / 12,032 | 507 / 194 | 3 / 0 |
| 10 | 30 | 3 / 1% | 48 | 81–83 | 1,364,422 | 1,366,813 | +0.18% | 3,290 / 1,649 | 234 / 119 | 0 / 1 |
| 50 | 10 | 0 / 0% | 512 | 91–93 | 1,345,127 | 1,340,438 | -0.35% | 1,380 / 1,495 | 29 / 21 | 0 / 0 |

On the original six profiles, the 18 CUBIC loads used 24,689,896 bytes
and the 18 BBR loads used 24,852,972 bytes (+0.66%). Across all nine
profiles, totals were 36,926,198 and 37,235,269 bytes (+0.84%). The
largest increase in any single matched pair was 8.13%. The sum of
loading times fell from 172.820 s to 118.509 s (−31.43%). Each profile
contributed three runs. Slow runs have more weight in this time total.

On the 2 Mbit/s small queue, BBR had no downlink queue drops across
six loads. It still overflowed the queue on some 5 and 10 Mbit/s runs.
On the 1 Mbit/s profile, BBR traded 1.325 s of extra loading time for
313 ms lower play P95. On the clean 50 Mbit/s link, ramping up cost
115 ms. The largest gains were on lossy 5 and 20 Mbit/s links.

BBR is the default for new configurations. The 10% traffic target was
met for this workload. Peak rates and other traffic mixes may differ.
These tests use one player per server, simulated links and a headless
client. They exclude rendering and long-running multiplayer competition.
Disabling `chunks.prioritize` also disables the terrain budget.

#### Earlier results without the BBR terrain budget

The following measurements from `c1bd0a6` used the window and batch
limits alone. The same column order and units apply.

| Mbit/s | RTT ms | Jitter ms / loss | Queue KiB | Seeds | CUBIC B | BBR B | Delta | Load ms | Play P95 ms | Queue drops |
| ---: | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 20 | 50 | 0 / 0% | 96 | 41–43 | 1,342,926 | 1,343,009 | +0.01% | 1,517 / 1,468 | 71 / 72 | 0 / 0 |
| 20 | 50 | 5 / 1% | 96 | 31–33 | 1,374,855 | 1,382,693 | +0.57% | 4,762 / 1,564 | 331 / 133 | 0 / 0 |
| 5 | 120 | 6 / 3% | 64 | 51, 52, 54 | 1,409,982 | 1,512,315 | +7.26% | 15,058 / 3,011 | 573 / 547 | 0 / 84 |
| 2 | 80 | 0 / 0% | 48 | 11–13 | 1,368,363 | 2,053,141 | +50.04% | 5,358 / 5,676 | 462 / 967 | 11 / 502 |
| 2 | 80 | 4 / 1% | 48 | 21–23 | 1,367,498 | 2,078,477 | +51.99% | 7,579 / 5,547 | 354 / 955 | 0 / 501 |
| 2 | 80 | 4 / 1% | 256 | 21–23 | 1,368,678 | 1,370,224 | +0.11% | 7,630 / 5,626 | 378 / 1068 | 0 / 0 |

Over 18 completed loads per controller, BBR used 29,178,519 bytes and
CUBIC used 24,695,906 bytes (+18.15% for BBR). This total weights each
profile equally by run count. It does not estimate a public server's
traffic mix or multiplayer fairness.

BBR substantially reduced loading time on the lossy 20 Mbit/s link.
At 2 Mbit/s with a 48 KiB queue it exceeded the 10% extra traffic budget
and increased play ping. With 1% loss, raising the queue to 256 KiB
eliminated queue drops in these runs, but BBR still had a median play
P95 above one second. CUBIC was the default in that revision.

### Transport burst

Run the opt-in transport comparison from the repository root.

```sh
cd native
cargo test --locked -p keel-tools --test weak_network compare_congestion -- --ignored --nocapture
```

Each run echoes 256 KiB over an established QUIC connection using the same
controller at both ends. The simulator gives each direction 25 ms delay,
2 MB/s bandwidth and a 64 KiB queue. Each row below shows medians over three
seeds in one local run. TX counts client UDP bytes including handshake and
retransmissions. Elapsed time starts after a one-byte warm-up echo.

| Extra jitter | Random loss | CUBIC ms | BBR ms | CUBIC TX bytes | BBR TX bytes |
|---|---:|---:|---:|---:|---:|
| None | 0% | 1061 | 248 | 278836 | 330854 |
| 0–5 ms | 0% | 1705 | 258 | 285918 | 350524 |
| 0–5 ms | 1% | 2864 | 377 | 294735 | 316274 |
| 0–5 ms | 5% | 2736 | 383 | 297328 | 313870 |

BBR finished faster in this burst test and sent more bytes. Random loss
excludes queue drops, and reordered packets can be declared lost by QUIC. Scheduling varies between runs. This test does not
measure multiplayer fairness, game latency or sustained throughput.

## Enhanced TCP comparison

Run the local 1.21.1 probe against a Keel server with the default compression
threshold 256. Use a fresh `keel-netsim` proxy per run (`--no-udp` for both
TCP modes and `--no-tcp` for QUIC). Use `-PprobeVanilla=true` for a client
that declines the login query, `-PprobeTcp=true` for required Keel TCP, or
neither for required QUIC. For warm TCP add `-PprobeCacheDir=build/probe-tcp`
and prime it once at the same address. All runs used view 7, simulation 4,
nine chunks per tick, 256 KiB queues and no added jitter or loss. All 249
chunks matched in coordinates, byte count (8,376,369) and content checksum.

Medians of three logins per setting. Stream totals include both directions
and the snapshot manifest when used, not TCP/IP or QUIC transport overhead.
Load time runs from the first position packet through chunk 249, excluding
login negotiation. Ping P95 is during that load, not steady-state latency.

| Mbit/s / RTT | Mode | Stream B | Load ms | Ping P95 ms |
|---|---|---:|---:|---:|
| 2 / 80 ms | Vanilla TCP | 1,150,160 | 4,585 | 1,624 |
| 2 / 80 ms | Keel TCP | 676,567 | 2,698 | 477 |
| 2 / 80 ms | Keel TCP warm | 264,359 | 1,667 | 200 |
| 2 / 80 ms | QUIC | 678,479 | 2,987 | 159 |
| 100 / 10 ms | Vanilla TCP | 1,149,392 | 1,350 | 14 |
| 100 / 10 ms | Keel TCP | 676,322 | 1,351 | 24 |
| 100 / 10 ms | Keel TCP warm | 264,196 | 1,440 | 14 |
| 100 / 10 ms | QUIC | 676,267 | 1,354 | 26 |

The TCP rows were repeated after adding the batch-ACK cap. Without that
cap, cold Keel TCP at 2 Mbit/s took 2,702 ms with 892 ms ping P95. The
simulator paces TCP reads; it does not model TCP loss recovery. These are
local workload comparisons, not Internet latency predictions.

## Vanilla comparison

Use a local offline official Minecraft 1.21.1 server with
`network-compression-threshold=256` for the baseline. For Keel, run a
Fabric 1.21.1 server with the same world and player save. Keep both on
127.0.0.1. Start a fresh proxy for each login. This example uses 2 Mbit/s
and 80 ms base RTT. Replace `--no-udp` with `--no-tcp` for QUIC.

```sh
cd native
cargo run --locked -p keel-tools --bin keel-netsim -- \
  --listen 127.0.0.1:25566 --upstream 127.0.0.1:25565 --no-udp \
  --delay 40ms --bandwidth 2mbit --queue 256KiB --seed 11
```

Choose the corresponding client command from the repository root.

```sh
# Vanilla TCP with per-packet zlib
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249 -PprobeVanilla=true
# Keel QUIC with an empty cache
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249
# Run twice on the same proxy port, using a dedicated directory per world
./gradlew :java:netty:chunkLoadProbe -PprobeChunks=249 -PprobeCacheDir=build/probe-terrain
```

The optional cache is scoped by proxy port and player. The probe checks
that the snapshot is readable after disconnect. Check `disk` for references
on the next login. In all modes check `decoded`, the sorted coordinate
hash `coords` and the decoded byte count. The probe counts bytes below
Minecraft compression for TCP and at the Keel stream boundary for QUIC.
Add `rx` and `tx` for the combined application stream including the
manifest. These totals exclude transport headers, QUIC handshakes,
transport ACKs and retransmissions.

### Local results

Three local servers ran concurrently with identical starting terrain
(seed 74103), creative player position (4048.5, 140, 4096.5), view
distance 7 and simulation distance 4. Each used a separate proxy, a
256 KiB queue in each direction and no configured jitter or random
loss. The TCP proxy paces reliable reads. It cannot reproduce TCP
loss recovery. The probe requests nine chunks per tick, times the first
position packet through chunk 249 and drains play pings as described
[above](#play-latency-during-chunk-loading). The static view contained
about 8.37 MB of uncompressed chunk packets.

The [individual runs](benchmarks/vanilla-1.21.1.csv) include three
series after warm-up, nine observations per mode and profile. The
first series used the standalone probe, the other two used the Gradle
test classes. The last series includes the rotating sampling refinement,
which produced identical byte totals in both offline packet replays.
The following medians use vanilla / empty Keel cache / returning Keel
player, in that order.

| Mbit/s | RTT ms | Stream bytes | Load ms | Play ping P95 ms |
| ---: | ---: | ---: | ---: | ---: |
| 2 | 80 | 1,150,033 / 804,339 / 616,345 | 4660 / 3613 / 2719 | 1629 / 180 / 164 |
| 5 | 120 | 1,147,079 / 802,155 / 615,121 | 2126 / 1775 / 1780 | 616 / 195 / 194 |
| 20 | 50 | 1,149,338 / 801,446 / 614,968 | 1476 / 1565 / 1607 | 100 / 100 / 95 |
| 100 | 10 | 1,148,970 / 801,869 / 615,156 | 1463 / 1545 / 1533 | 68 / 64 / 43 |

Over 36 loads per mode, the streams totalled 41,343,499 bytes for
vanilla, 28,891,809 for cold Keel (−30.12%) and 22,163,001 for warm
Keel (−46.39%). Cold loads took 22.5% and 16.5% less time on the two
slower links. They still took 89 and 82 ms longer on the faster links.
The results cover one world and fixed client demand. They exclude
rendering and cannot predict every modded world's compression ratio.

A separate 16-player Keel check used the shared 24 Mbit/s profile
below with 1% loss and seeds 31–33. Median load was 4500.5 ms, median
play P95 was 242.5 ms and the median Jain index was 0.9970.

## Multiplayer chunk loads

This comparison keeps BBR at both ends. The baseline server at
`82bc7db` uses independent per-player budgets. The candidate adds the
[server-wide budget](architecture.md#shared-bbr-scheduling). Run the
same probe and simulator from the candidate checkout against both
servers. Without `--shared-downlink` each UDP flow gets its own queue
and bandwidth. The flag shares the server-to-client UDP shaper on one
proxy. Uplinks remain independent and TCP behaviour is unchanged.

Build the proxy with `cd native && cargo build --locked -p keel-tools --bin keel-netsim`.
Use the [offline Fabric setup](#play-latency-during-chunk-loading) with
`chunks.prioritize=true`, `quic.port=0` and `quic.congestion=bbr`.
For the 16-player profile, run the proxy from the repository root.

```sh
native/target/debug/keel-netsim --no-tcp --shared-downlink \
  --listen 127.0.0.1:25566 --upstream 127.0.0.1:25565 \
  --down-bandwidth 24mbit --down-queue 160KiB --delay 40ms \
  --loss 1% --jitter 4ms --seed 31
```

Run the probe from another terminal.

```sh
./gradlew :java:netty:chunkLoadProbe -PprobePlayers=16 -PprobeChunks=249 \
  -PprobePort=25566 -PprobeConfig=run/config/keel.properties
```

The task defaults to one player named `KeelProbe`. With multiple players
it uses `KeelProbe1` through `KeelProbeN`. Each has a separate QUIC
connection and a cold chunk dictionary. The clients wait for one another
before acknowledging the end of configuration, then enter play together.
The timer starts at each client's first position packet. Each client
sends play pings every 100 ms until it decodes the target, then drains
all outstanding replies. All clients stay connected until the last
client finishes. The run fails on TCP fallback or an incomplete load.

For mixed RTT, use eight players. Set the main proxy to 20 ms one-way
delay, 3 ms jitter, 1% loss, 12 Mbit/s down and a 96 KiB queue. Route
even-numbered players through an additional proxy by passing
`-PprobeSecondPort=25567` and starting this extra hop. Count traffic only
at the main proxy.

```sh
native/target/debug/keel-netsim --no-tcp --listen 127.0.0.1:25567 \
  --upstream 127.0.0.1:25566 --delay 50ms
```

### Workload and metrics

Two servers on loopback ran each pair concurrently with distinct proxy
ports. Both used copies of world seed 74103, view distance 7, simulation
distance 4 and a 5 s QUIC handshake deadline. All player saves started
in creative mode at (4048.5, 140, 4096.5). A warm-up login preceded
measurement. The probe requested nine chunks per tick. Every player
received 249 distinct chunks, about 8.37 MB decoded. Restart each proxy
for every run and collect final UDP counters about 400 ms after exit.
Totals include login, play traffic, drops and retransmissions. The
downlink alone has a bandwidth limit. Delay, random loss and jitter
apply in both directions. Jitter is uniform from zero to the listed
maximum.

`jain` measures the distribution of delivered Keel stream bytes, sampled
at chunk boundaries, from the last player's start to the first player's
completion. For byte deltas x across n players the index is
`sum(x)^2 / (n * sum(x^2))`. Equal shares score 1. `mean_1s` averages
the index over complete non-overlapping seconds in that interval. A
second without progress scores zero. Fewer than one full second yields
no one-second score. These metrics describe useful stream delivery,
excluding QUIC retransmissions.

### Results

Each cell shows baseline / shared, taking the median of three runs per
profile. Play P95 is the median of the players' individual P95s in a
run. Worst P95 is the highest individual P95. Spread is the difference
between the fastest and slowest load in the same run. Drops are
downlink queue overflows, excluding simulated random loss.

| Players | Mbit/s | Base RTT ms | Jitter ms / loss | Queue KiB | Seeds | Jain | Mean 1 s | Play P95 ms | Worst P95 ms |
| ---: | ---: | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| 8 | 16 | 80 | 0 / 0% | 128 | 11–13 | .9400 / .9991 | .9204 / .9931 | 300 / 174 | 365 / 247 |
| 8 | 12 | 80 | 4 / 1% | 96 | 21–23 | .8984 / .9995 | .8844 / .9913 | 351 / 223 | 421 / 253 |
| 12 | 12 | 80 | 2 / 0% | 96 | 41–43 | .8516 / .9982 | .8339 / .9914 | 394.5 / 209 | 495 / 290 |
| 16 | 24 | 80 | 4 / 1% | 160 | 31–33 | .9335 / .9978 | .9123 / .9867 | 459 / 240 | 568 / 274 |
| 8 | 12 | 40 and 140 | 3 / 1% | 96 | 101–103 | .8899 / .9883 | .8948 / .9786 | 322 / 256 | 549 / 393 |
| 8 | 100 | 16 | 0 / 0% | 512 | 91–93 | .9939 / .9973 | .9931 / .9942 | 59 / 57 | 182 / 131 |

| Players / Mbit/s | Spread ms | Median load ms | Last load ms | Drops | Total UDP change |
| --- | ---: | ---: | ---: | ---: | ---: |
| 8 / 16 | 1763 / 215 | 5070.5 / 5526 | 5762 / 5561 | 577 / 115 | −5.32% |
| 8 / 12 | 3061 / 385 | 6861 / 7525.5 | 7911 / 7730 | 646 / 56 | −5.47% |
| 12 / 12 | 5629 / 497 | 9705.5 / 11471 | 11331 / 11673 | 1530 / 462 | −7.37% |
| 16 / 24 | 2932 / 476 | 6621.5 / 7160 | 7651 / 7444 | 4202 / 370 | −16.60% |
| 8 / 12 mixed | 3711 / 1128 | 6456.5 / 7541.5 | 8193 / 8178 | 556 / 94 | −4.92% |
| 8 / 100 | 286 / 190 | 1558 / 1738.5 | 1756 / 1963 | 0 / 0 | +0.03% |

Across 180 player loads per policy, the combined upstream and downstream
UDP input fell from 276,429,582 to 253,164,119 bytes (−8.42%). Queue
drops fell from 21,993 to 3,752 (−82.94%). Traffic changes use sums
over all three seeds. The shared budget narrowed completion gaps and
lowered play P95 in every profile, but increased median loading time in
all six. The last player finished later on the 12-player and 100 Mbit/s
profiles. These local static-view measurements exclude rendering,
terrain generation during travel and unrelated WAN traffic. Thread
scheduling and flow arrival order can vary even with the same seed.

## A typical session

1. Start the dev server: `./gradlew :platform:modern:1.21.1-fabric:runServer`.
   Set `online-mode=false` in `run/server.properties` to use dev accounts.
2. Start the simulator in front of it (see above), then type `keel trace start`
   in the server console.
3. Join the server through the simulator:
   `./gradlew :platform:modern:1.21.1-fabric:runClient --args="--quickPlayMultiplayer 127.0.0.1:25566"`.
   Play the scenario you want to measure: flying through new chunks, a mob farm,
   redstone, and so on.
4. Compare encodings with `keel-trace bench` on the recorded trace.
