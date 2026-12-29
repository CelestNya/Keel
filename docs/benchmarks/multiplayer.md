# Multiplayer performance and memory

[More benchmarks](README.md) · [Settings](../configuration.md) · [Chunk scheduling](../architecture.md#scheduling)

## Transport comparison

**32 players received 7,968 chunk deliveries in about 1.5 seconds on each
transport.** Both Keel modes cut application traffic by about 45% on the
same local world. Each player received the same 249 distinct chunk coordinates
without using a disk cache.

At 32 players, Keel TCP used **18.2% less server CPU time during join**
than Keel QUIC and its online working set was **88.7 MiB smaller**.
During the nine seconds of movement, QUIC used less CPU time
(2.26 vs 3.38 seconds). Neither mode reached the 50 ms tick budget
in the sampled load or movement intervals. These measurements cover
one local server per transport, with two runs at each player count.

### Simultaneous joins

| Players | Connection | Stream (MiB) | Load (s) | Join CPU (s) | Mean MSPT | P95 MSPT |
|---:|---|---:|---:|---:|---:|---:|
| 8 | Vanilla | 11.83 | 1.415 | 1.87 | 2.52 | 4.88 |
| 8 | Keel QUIC | 6.53 | 1.416 | 1.20 | 2.76 | 3.96 |
| 8 | Keel TCP | 6.53 | 1.414 | 0.91 | 2.78 | 4.15 |
| 16 | Vanilla | 23.70 | 1.436 | 3.10 | 3.30 | 6.63 |
| 16 | Keel QUIC | 13.08 | 1.445 | 1.46 | 4.11 | 7.50 |
| 16 | Keel TCP | 13.08 | 1.435 | 1.59 | 4.08 | 7.46 |
| 32 | Vanilla | 47.52 | 1.478 | 6.89 | 5.94 | 9.23 |
| 32 | Keel QUIC | 26.19 | 1.495 | 3.05 | 7.36 | 11.62 |
| 32 | Keel TCP | 26.20 | 1.478 | 2.50 | 6.81 | 10.74 |

At 32 players, join CPU time fell **55.7% with QUIC** and **63.7% with
Keel TCP** relative to vanilla. Both had higher mean tick times during
loading. The busiest sampled tick across all 18 runs took 12.55 ms.

The load clock starts when all clients acknowledge configuration together.
It stops after the last client receives its chunks and pending ping replies.
Each client records both directions of its application stream through its own
completion, including framing and excluding transport headers, acknowledgements
and retransmissions. CPU seconds include login and add up time across server
threads. MSPT measures the duration of a server tick during loading.

### Movement and memory

| Players | Connection | Mean MSPT | P95 MSPT | CPU (s) | Working set (MiB) | Heap (MiB) |
|---:|---|---:|---:|---:|---:|---:|
| 8 | Vanilla | 1.01 | 1.77 | 0.48 | 1,923.6 | 229.4 |
| 8 | Keel QUIC | 0.97 | 1.56 | 0.84 | 2,076.8 | 243.0 |
| 8 | Keel TCP | 1.01 | 1.55 | 1.82 | 1,971.1 | 243.2 |
| 16 | Vanilla | 1.62 | 2.11 | 0.90 | 1,943.0 | 240.7 |
| 16 | Keel QUIC | 1.61 | 2.24 | 0.66 | 2,098.2 | 260.4 |
| 16 | Keel TCP | 1.68 | 2.19 | 2.12 | 1,994.2 | 256.5 |
| 32 | Vanilla | 3.61 | 4.53 | 3.05 | 1,947.8 | 249.4 |
| 32 | Keel QUIC | 3.52 | 4.38 | 2.26 | 2,131.9 | 269.7 |
| 32 | Keel TCP | 3.71 | 4.55 | 3.38 | 2,043.2 | 267.8 |

After loading, everyone flew in circles inside one chunk at 20 movement
updates per second. We allowed two seconds to settle, timed nine seconds
without more terrain, then requested a full GC while everyone stayed
connected. The Windows working set includes resident heap pages and native
memory. Process totals also reflect JVM warmup, caches and allocation history.
Their differences cannot establish a fixed memory cost per player.

### Test setup and data

[Download all 18 measured rounds](multiplayer-1.21.1.csv). Each row records
one group of players. Divide `stream_bytes` by 1,048,576 for MiB. Average
the two rows for a given transport and player count, including the two
per-run P95s. Reductions use unrounded means and the matching vanilla control.

- Minecraft 1.21.1, Fabric Loader 0.17.3, Windows x64, Ryzen 9 9950X, JDK 21,
  G1, 2–5 GiB server heap and eight processors visible to the server JVM.
- Three fresh server processes ran in order. The first had no Keel and used
  the vanilla 256-byte Zlib threshold. The next two used `bfbd18b` with
  default server settings. Headless clients in a separate process selected
  QUIC and then Keel TCP directly to isolate the two transports.
- Each server started from a copy of the same pregenerated world, with view
  distance 7, simulation distance 4, mob spawning off and random ticks off.
  Each client requested nine chunks per tick. Coordinates matched across runs.
  Live chunk contents varied slightly as the world ticked.
- Each server warmed up with 16 players, then ran 8, 16, 32, 32, 16 and 8.
  The CSV retains the original round numbers starting at 2. JMX sampled
  changes in the tick time array every 300 ms. GC requests were outside
  the timed intervals.

These short loopback trials measure login and local movement. CPU and memory
can vary between JVMs. For slower networks see the
[simulated links](README.md#fabric-1211-simulated-links).

## Concurrent QUIC joins

A local Fabric 1.21.1 server ran under Windows x86-64 on a Ryzen 9 9950X,
JDK 21, G1, 2–5 GiB heap and eight processors visible to the JVM. Each
server used a copy of the same ordinary world with view distance 7 and
simulation distance 4. Mob spawning and random ticks were off. Clients
ran in a separate process using the headless protocol probe. No client
disk cache, rendering or public network was involved.

[All 42 measured rounds](scheduler-1.21.1.csv) cover normal load, tick
pressure and recovery. This separate experiment used QUIC throughout.
We compared the baseline, the low-RTT experiment (`rtt_only`) and the same
experiment with a 35 ms server tick guard. The CSV and tables use the
original build labels `6641ff8` for the baseline (commit `97ad189`) and
`668ee74` for the guarded build (commit `bfbd18b`).
All builds used BBR, Zstd level 3 and a 4 MiB window. We started six fresh
servers. The first three ran the baseline, RTT only and guarded builds.
The next three ran the guarded, baseline and RTT only builds. After one
16-player warmup, each server ran three simultaneous 32-player joins
under normal conditions, three with synthetic tick
pressure, then one after pressure was removed. Each client requested
nine chunks per tick. All received 249 distinct chunks with matching
coordinates, with no client disk cache.

The load interval starts when the probe releases all configuration
acknowledgements and ends after everyone has received their chunks and
outstanding ping replies. CPU seconds include login. We sampled the
server tick array over JMX every 300 ms and requested GC outside the
load interval. Stream sizes include both directions and framing but
exclude UDP headers and retransmissions. Tables show six-run means,
including the mean of per-run P95s. Maxima and counts cover all six runs.

### Normal load

| Build | Load (s) | Mean MSPT | P95 MSPT | Max MSPT | Ticks ≥50 ms | CPU (s) | Stream (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| 6641ff8 | 1.838 | 6.49 | 9.54 | 13.61 | 0/219 | 3.99 | 26.21 |
| RTT only | 1.536 | 7.63 | 10.71 | 12.52 | 0/184 | 4.08 | 26.18 |
| RTT and tick time | 1.538 | 7.29 | 10.68 | 12.92 | 0/185 | 4.10 | 26.19 |

The guarded build finished 16.3% sooner than the baseline. It processed
more chunks per tick, increasing mean tick time by 0.80 ms. The tests
do not show a consistent reduction in server CPU or process memory.

### Synthetic tick pressure

A test-only Java agent requested a 41 ms sleep inside each server tick.
This reduced the remaining tick budget without simulating CPU contention
or a particular modpack. The server's rolling mean takes time to respond.
The first join started 3.8 s after enabling the delay, so the mean could
cross a threshold during that join. The numbers include the sleep.

| Build | Load (s) | Mean MSPT | P95 MSPT | Max MSPT | Ticks ≥50 ms | CPU (s) | Stream (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| 6641ff8 | 2.879 | 46.01 | 47.75 | 53.95 | 8/345 | 3.11 | 26.26 |
| RTT only | 2.590 | 46.22 | 48.48 | 54.89 | 12/312 | 3.00 | 26.24 |
| RTT and tick time | 2.866 | 45.80 | 47.93 | 53.61 | 7/345 | 3.24 | 26.28 |

The guard removes the extra BBR allowance at a mean tick time of
35 ms. The original network and client ACK limits remain active.
After the delay was removed, the two final joins averaged 1.50 s
with the guard and 1.80 s on the baseline. These short tests cannot
predict performance on a sustained production workload.

### Shared bottleneck

Four clients shared a 12 Mbit/s downlink with 25 ms delay per direction,
a 256 KiB queue and 0.1% simulated UDP loss (seed 11). To isolate
QUIC from TCP fallback, the test clients in both arms
allowed 4 s for QUIC and delayed TCP by 2.5 s. The shipped connection
timeouts are unchanged. Each server had one warmup and two timed rounds.
All four players received 249 distinct chunks per round. At this RTT
the new floor stays inactive. Mean load time was 3.10 s on the baseline
and 2.98 s with the patch. This checks compatibility on one simulated
link and does not predict internet performance.

## Earlier Zstd window experiment

This experiment used the previous `6393280` baseline. It was separate
from the scheduler tests above. The first Keel TCP comparison changed only the server's outgoing window.
Each trial used 32 clients and four areas spaced 320 blocks apart.
After login the server teleported everyone to the next area three
times. Each client received 996 distinct chunk coordinates, plus
one repeat per transfer. At the last stop we requested a full GC
and sampled the server process with all clients still online.

| Server window | Working set (MiB) | Private committed (MiB) | Java heap (MiB) | Transfer CPU (s) | Three transfers (s) |
|---|---:|---:|---:|---:|---:|
| 4 MiB | 2,194.8 | 2,669.6 | 341.2 | 16.52 | 5.63 |
| 2 MiB | 2,126.4 | 2,602.5 | 340.5 | 17.55 | 6.39 |

Each row averages two fresh servers in A/B and B/A order. The 2 MiB
window reduced the working set in both pairs. Transfer time varied,
including one slow final teleport. The short initial join alone did
not show a consistent working set reduction. Process totals include
the JVM, native allocations and caches. Dividing their difference by
32 does not measure a fixed allocation per player.

We repeated the comparison with all four regions force-loaded on the
server. Each build had one 16-player warmup and two measured runs with
32 players. All clients loaded 996 chunks without repeats. Times and
CPU include the three transfers after the initial load. Both endpoints
used the same window in this follow-up.

| Window | Working set (MiB) | Private committed (MiB) | Transfer CPU (s) | Three transfers (s) | Mean MSPT |
|---|---:|---:|---:|---:|---:|
| 4 MiB | 2,302.4 | 2,657.3 | 6.41 | 4.47 | 6.61 |
| 2 MiB | 2,252.7 | 2,611.2 | 7.02 | 4.44 | 6.87 |

The smaller window saved memory but used more server CPU in both
experiments. We kept the 4 MiB default on modern builds.

Ten isolated server recordings covered the modern loader targets from
1.20.1 to 26.4. We replayed identical packets and flush boundaries at
Zstd level 3 and verified decoding in each run. The 4 MiB window sent
8,979,846 bytes in total and the 2 MiB window sent 8,981,455 (+0.018%).
Eight recordings had equal sizes. Both 26.4 recordings grew slightly,
by at most 0.079%. A 1 MiB window increased the total to 8,982,312.
Longer sessions with distant repeats may benefit more from a larger
window. The mod preserves explicit settings, including existing
4 MiB configurations.
