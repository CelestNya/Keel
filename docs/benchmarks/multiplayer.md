# Concurrent joins and compression memory

[More benchmarks](README.md) · [Settings](../configuration.md) · [Chunk scheduling](../architecture.md#scheduling)

## Concurrent QUIC joins

A local Fabric 1.21.1 server ran under Windows x86-64 on a Ryzen 9 9950X,
JDK 21, G1, 2–5 GiB heap and eight processors visible to the JVM. Each
server used a copy of the same ordinary world with view distance 7 and
simulation distance 4. Mob spawning and random ticks were off. Clients
ran in a separate process using the headless protocol probe. No client
disk cache, rendering or public network was involved.

We compared commit `6641ff8`, the earlier low-RTT experiment rebased
onto it, and the same experiment with a 35 ms server tick guard. All
builds used BBR, Zstd level 3 and a 4 MiB window. We started six fresh
servers. The first three ran the baseline, RTT only and guarded builds.
The next three ran the guarded, baseline and RTT only builds. After one 16-player warmup, each server ran three simultaneous
32-player joins under normal conditions, three with synthetic tick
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

This experiment used the previous `02aebe9` baseline. It was separate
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
