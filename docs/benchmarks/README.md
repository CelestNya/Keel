# Network benchmarks

[Keel](../../README.md) · [简体中文摘要](../../README.zh-CN.md#性能实测) · [How to measure your server](../measurement.md)

![Keel on Minecraft 1.21.1. Downlink fell 96.97% at an ATM10 base. During a return visit at 2 Mbps, P95 ping fell 89.9% and load time fell 41.7%.](highlights.svg)

The chart compares vanilla networking with QUIC, Keel's first choice on a
default installation. Each pair starts at zero and uses its own scale.
The base comparison uses two live sessions. The 2 Mbps results use a
simulated 80 ms round trip, a returning Keel client and nine runs per mode.
The TCP-only test below has its own vanilla control.

| Question | Measurements | Comparison |
|---|---|---|
| What does a server gain and what does it cost? | [8, 16 and 32 players](multiplayer.md#transport-comparison) | Vanilla, Keel QUIC and Keel TCP traffic, load time, CPU, MSPT and memory |
| How does Keel handle busy ticks? | [32-player scheduler tests](multiplayer.md#concurrent-quic-joins) | QUIC startup with and without simulated tick pressure |
| How much data does a modpack send? | [All the Mods 10](#all-the-mods-10) | Vanilla and Keel at an industrial base and in a new world |
| How much do small uploads cost? | [Compact uplink](uplink.md) | Original and compact Keel framing on identical packets |
| How long does terrain processing take, and how much memory does the index use? | [Terrain replay](p16.md#follow-up-on-all-15-targets) | Codec timings and sender dictionary arrays across 15 builds and GTNH |
| How does Keel handle poor connections? | [Simulated links](#fabric-1211-simulated-links) and [Java 8 outages](p16.md#java-8-outage-recheck) | Traffic, latency and recovery |
| What happens on older Forge versions? | [GT New Horizons](p16.md#gt-new-horizons-284) and [Java 8 sessions](p16.md#live-java-8-sessions) | Login, terrain reuse and TCP compatibility |

The tests on this page predate the terrain and compact upload changes.
The linked reports identify their own builds. Live runs include differences
in game activity. Replays hold the packet input fixed.

## All the Mods 10

| Test environment | Details |
|---|---|
| Host | AMD Ryzen 9 9950X, 96 GB RAM, Windows 11 x64 |
| Game | Minecraft Java Edition 1.21.1, All the Mods 10 5.3, NeoForge 21.1.215, Microsoft OpenJDK 21.0.6 |
| Network | One client and a dedicated server on the same PC, loopback, no simulated delay or loss |
| Server | View distance 10, simulation distance 10, vanilla compression threshold 256 bytes |
| Keel | Streaming Zstd level 3, 4 MiB window, terrain and play compression enabled, adaptive compression and public payload caching off |

Both tests count **server-to-client application stream bytes**, including framing.
They exclude transport headers, transport handshakes, acknowledgements and retransmissions.
One MiB is 1,048,576 bytes. Percentages use unrounded values.
These measurements describe traffic volume; they do not measure FPS, end-to-end latency or memory requirements.

### Industrial base: two live connections

Both runs started from copies of the same world and player state. The TCP run kept
the entire modpack and disabled `quic.enabled` and `tcp.enabled` on both sides.
The QUIC run used Keel with the player's existing terrain cache. Each mode ran once.
The clock started when the client network pipeline became active, before the world rendered.

| Interval | Vanilla TCP | Keel QUIC | Downlink reduction |
|---|---:|---:|---:|
| Login and initial loading, 0–60 s | 462.24 KiB/s | 121.70 KiB/s | 73.67% |
| Machines running, 60–150 s | 293.77 KiB/s | 8.90 KiB/s | **96.97%** |
| Full interval, 0–150 s | 52.90 MiB | 7.91 MiB | **85.04%** |

Both clients received 453 full chunks in the first minute. In the next 90 seconds,
each received **84,600 block entity updates and zero full chunks**. Those updates
accounted for 85.81% of vanilla downlink bytes. Minecraft compresses each eligible
packet separately. Keel can reuse patterns across successive updates.

#### Five-second intervals

We divided the steady 90 seconds into 18 non-overlapping intervals, matching
each QUIC interval with the same elapsed time in the TCP run. Every interval
contained 4,700 block entity updates on each connection. The measured downlink
reduction ranged from **96.51% to 97.26%**, with a median of **97.03%**.
The full interval used 25.82 MiB on TCP and 0.78 MiB on QUIC, a ratio of about 33:1.

The [in-game screenshot](atm10-hud.jpg) comes from a separate session. Its 97.2%
compares a measured 8.26 KiB/s with an estimated 298 KiB/s. For comparison,
at 95–100 seconds in the instrumented QUIC run, the client also received
8.26 KiB/s. Recompressing those packets individually yielded 294.21 KiB/s
and a 97.19% reduction. The screenshot's cumulative values cover a different duration.

The two runs differed slightly in timing and movement. The TCP player moved up to
6.07 blocks from the starting position at the sampled times. Restricting the analysis
to intervals with matching start and end positions within each run gave 96.96% savings.
The QUIC UDP payload rate was 9.93 KiB/s during steady operation, including QUIC overhead.
We did not collect an equivalent TCP transport counter.

#### Checking the vanilla baseline

A temporary client counter recompressed every received game packet with a fresh
Zlib history, accounting for the login compression transition, threshold and VarInt
headers. In the TCP run, all 91 one-second boundaries from 60 through 150 seconds
matched the measured stream byte count. Applying the same calculation to the QUIC
packets gave **96.99%** steady-state savings and **85.04%** over the full run.

| QUIC interval | Full Zlib calculation | HUD estimate | Baseline error |
|---|---:|---:|---:|
| 0–60 s | 458.69 KiB/s | 622.13 KiB/s | +35.63% |
| 60–150 s | 295.96 KiB/s | 296.61 KiB/s | +0.22% |
| 0–150 s | 361.05 KiB/s | 426.82 KiB/s | +18.22% |

The HUD samples large packets. A burst of dissimilar mod data during login skewed
the cumulative baseline. The headline results use measured TCP and QUIC counters.

**Recalculate from the [cumulative counters](atm10-5.3.csv):** subtract the start row
from the end row for each transport, using zero for the connection start. Divide
`stream_rx` by elapsed seconds for each run, then calculate `100 × (1 − QUIC rate / TCP rate)`.
For example, the steady interval contains 27,073,702 TCP bytes in 90.000 s and
820,481 QUIC bytes in 89.999 s. The `*_rx` columns are bytes; `zlib_rx` and `hud_rx`
are the full and sampled vanilla baselines. `block_zlib_rx` covers block entity updates
alone. Blank cells are inapplicable. The live test saved counters only.

### New world: creative flight replay

A separate 98.103-second session covered about 501 horizontal blocks and 1,224 full
chunk deliveries at 1,154 distinct positions. We replayed the same 202,388 downlink
packets through both encoders and checked every Keel decode byte for byte.

| Interval | Vanilla Zlib model (bytes) | Keel replay (bytes) | Reduction |
|---|---:|---:|---:|
| Initial sync, 0–30 s | 13,030,532 | 7,646,260 | 41.32% |
| Stationary, 30–55 s | 962,001 | 301,540 | 68.65% |
| Flight, 55–80 s | 5,133,884 | 1,948,599 | **62.04%** |
| Flight through disconnect, 55–98.103 s | 8,984,833 | 3,713,309 | 58.67% |
| Entire session | 22,977,366 | 11,661,109 | **49.25%** |

The longer flight window includes the shorter one and 309 later chunk deliveries.
The vanilla model used per-packet Zlib level 6. Keel started with an empty cache,
replayed the recorded flushes and split batches at approximately 256 KiB.
The replay excludes the Keel hello and live event-loop timing. A flush can span a
window boundary. These figures compare encodings of a single recording.

## Fabric 1.21.1: simulated links

On a separate test world, a headless client loaded 249 chunks at view distance 7
and simulation distance 4. Each link used a 256 KiB queue per direction with no
added jitter or random loss. Each cell is the median of nine runs per mode.
The client requested nine chunks per tick. Load time runs from the first player
position packet to decoding chunk 249. Play ping measures in-game round trips during loading.

| Link / base RTT | Vanilla load | QUIC, empty cache | QUIC, returning player | Play ping P95 (vanilla / empty / returning) |
|---|---:|---:|---:|---:|
| 2 Mbit/s / 80 ms | 4,660 ms | 3,613 ms | 2,719 ms | 1,629 / 180 / 164 ms |
| 5 Mbit/s / 120 ms | 2,126 ms | 1,775 ms | 1,780 ms | 616 / 195 / 194 ms |
| 20 Mbit/s / 50 ms | 1,476 ms | 1,565 ms | 1,607 ms | 100 / 100 / 95 ms |
| 100 Mbit/s / 10 ms | 1,463 ms | 1,545 ms | 1,533 ms | 68 / 64 / 43 ms |

Across [36 loads per mode](vanilla-1.21.1.csv), **both directions combined** used
41,343,499 stream bytes on vanilla TCP, 28,891,809 on cold QUIC (−30.12%) and
22,163,001 on warm QUIC (−46.39%). On the two faster links, cold QUIC took
82–89 ms longer despite moving fewer bytes. The simulator paces TCP reads and
cannot reproduce TCP loss recovery. The probe excludes rendering.

### TCP-only hosting

On the 2 Mbit/s link a returning player loaded the same 249 chunks in
**1.67 s instead of 4.59 s**, a 63.6% reduction. The stream used **77.0%
fewer bytes**. Even the first visit cut load time by 41.2%.

A separate test used the same Keel server for every login. The vanilla client
declined the TCP upgrade. All runs delivered the same 249 chunks (8,376,369
decoded bytes with matching coordinates and checksums). Each row shows the
median of three logins. Stream totals include both directions and any cache manifest.

| Link / base RTT | Transport | Stream bytes | Load time | Play ping P95 |
|---|---|---:|---:|---:|
| 2 Mbit/s / 80 ms | Vanilla TCP | 1,150,160 | 4,585 ms | 1,624 ms |
| 2 Mbit/s / 80 ms | Keel TCP, empty cache | 676,567 | 2,698 ms | 477 ms |
| 2 Mbit/s / 80 ms | Keel TCP, returning player | 264,359 | 1,667 ms | 200 ms |
| 100 Mbit/s / 10 ms | Vanilla TCP | 1,149,392 | 1,350 ms | 14 ms |
| 100 Mbit/s / 10 ms | Keel TCP, empty cache | 676,322 | 1,351 ms | 24 ms |
| 100 Mbit/s / 10 ms | Keel TCP, returning player | 264,196 | 1,440 ms | 14 ms |

Compare rows within each test. The TCP-only and QUIC trials used different chunk
samples and server setups.

### Entity and light updates

Two clients watched moving animals and changing light on loopback, one with
`compression.play` enabled and one with it disabled. Four of [six paired trials](play-1.21.1.csv)
matched in packet counts and checksums. Trials 1 and 4 had different entity counts.
The matched trials covered 1,600 ticks, 30,323 entity updates and 1,334 light updates
per setting, with no new chunks. Enabling play compression reduced the QUIC downlink
stream from 306,876 to 237,718 bytes (22.54%) and downlink UDP payload from 379,248
to 309,526 bytes (18.38%). Both clients used Keel throughout this test.

## Java 8: login and teleport

This earlier build had no Forge TCP terrain mode or protocol 5 bulk layers.
[Updated login and teleport results](p16.md#live-java-8-sessions) cover both.

We ran graphical clients and dedicated servers on Windows 11 x64, Java 8u451,
AMD Ryzen 9 9950X and 96 GB RAM. Each loader used independent copies of its
saved world, seed `20261227`, view distance 4 and vanilla compression threshold
256 bytes. The player joined at `(256.5, 63, 256.5)`. Four seconds after joining,
the server issued `tp <player> 32 115 32`, then disconnected the player five
seconds later. Each transport ran once per target on loopback with offline test
identities. Both sides had Keel installed. The vanilla run disabled both enhancements
in the client configuration. The Keel runs used Zstd level 6 with a 1 MiB window,
terrain caching and play compression. Each comparison started with an empty cache.

| Minecraft and loader | Vanilla TCP | QUIC | Reduction | Keel TCP | Reduction |
|---|---:|---:|---:|---:|---:|
| 1.7.10 Forge 10.13.4.1614 | 308,818 | 291,632 | 5.57% | — | — |
| 1.12.1 Forge 14.22.1.2485 | 285,964 | 182,940 | 36.03% | — | — |
| 1.12.2 Forge 14.23.5.2864 | 307,887 | 195,705 | 36.44% | — | — |
| 1.16.5 Fabric 0.17.3 | 559,189 | 314,495 | 43.76% | 311,584 | 44.28% |
| 1.16.5 Forge 36.2.42 | 653,900 | 339,673 | 48.05% | 410,882 | 37.16% |

These are downlink stream bytes from connection to disconnect, including framing
and excluding transport overhead. Client and server totals agreed. Dynamic world
updates and batching can vary across runs. This short route gives no estimate of
long-session savings, CPU cost or performance on a lossy network. A server-list
ping uses a separate connection and is excluded.

We then restarted each QUIC client, rejoined the same endpoint and teleported back
to `(256, 115, 256)`. The return leg covered the route in reverse. Disk references
count verified ranges, including repeated uses of the same range. On 1.7.10 a bulk
packet already contains zlib-compressed data. Keel preserves those bytes, which
limits cold-cache savings but permits exact reuse on subsequent visits.

| Target | Return downlink (bytes) | Disk references | Manifest (bytes before Zstd) |
|---|---:|---:|---:|
| 1.7.10 Forge | 159,679 | 37 | 1,413 |
| 1.12.1 Forge | 104,267 | 288 | 8,965 |
| 1.12.2 Forge | 115,193 | 296 | 9,669 |
| 1.16.5 Fabric | 202,619 | 497 | 16,085 |
| 1.16.5 Forge | 223,918 | 498 | 16,085 |

**Same-packet check.** We also replayed 12,716 recorded clientbound packets from
the five vanilla sessions through the Java transforms with and without terrain
caching. All decoded packets matched their original bytes. Using the recorded
flush boundaries and Zstd level 6, the 1.7.10 cold replay grew from 290,669 to
291,094 bytes with terrain records. This 425-byte cost is the trade-off for
enabling reuse. The other four cold replays used fewer bytes with terrain caching.
The replay excludes login negotiation and has no disk offers.

**Codec memory.** On the same host, after compressing, flushing and decoding a
64 KiB block in streaming mode, Zstd 1.6.0 reported 4,449,809 bytes for the
encoder and 1,537,824 for the decoder (`ZSTD_sizeof_CCtx` and `ZSTD_sizeof_DCtx`).
That is 5.71 MiB per endpoint for the two contexts. It excludes JVM memory, Netty
buffers, QUIC state, replay storage, application buffers and terrain dictionaries.
At the end of the cold QUIC sessions the dictionary held 285 KiB on 1.7.10,
1.41 and 1.53 MiB on 1.12.1 and 1.12.2, and 2.63 MiB on both 1.16.5 loaders.
The dictionary is allocated on demand. Its payload limit per connection is 10 MiB
with retention enabled or 8 MiB without it. Snapshot and index memory are separate.

### Java 8: simulated outage

We ran a separate graphical client session for each of the five targets through
`keel-netsim` on loopback. Both directions used an 8 Mbit/s limit, 25 ms delay,
3 ms jitter and 0.5% configured packet loss. After login the simulator dropped
all UDP traffic for 10 seconds, exceeding the default 8-second QUIC idle timeout.
On all five targets, the client and server both reported resuming the same stream.
`/keel stats` reported one resumption per connection. Each player then received
a teleport and terrain updates without logging in again. These runs test a short
outage with an intact server session. Longer outages and real WAN paths can
produce different results.
