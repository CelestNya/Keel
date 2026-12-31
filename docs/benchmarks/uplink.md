# Compact uplink replay

[Other benchmarks](README.md) · [Measurement guide](../measurement.md) · [Protocol](../protocol.md#compact-uplink)

[Compact client framing](../protocol.md#compact-uplink) reduces the cost of
frequent small writes. For example, a three-byte standing update on Forge
1.7.10 previously cost five bytes per flush. Once cached, a repeat costs
one byte. Compact framing adds no timer to uploads. Movement, keepalives
and control messages can still cost more than vanilla over a short interval.
The HUD can therefore show negative stream savings for uploads.

## Same-packet comparison

The table includes historical Forge 1.12.1 results. The current
[supported build](../support.md#loader-versions) for that series is 1.12.2.

Two isolated graphical QUIC sessions per target used a dedicated loopback
server, a fresh world with seed 20261227, view distance 5, an OP account and
the traffic HUD. After login, the player waited 11 seconds, then the server
issued three teleports four seconds apart to Y=180, allowing the player to
fall. Recording ended around 29 seconds after joining. Capture 1 used the original framing. Capture 2 used compact uploads.

Both encodings used the **same packets and flush boundaries** for each trace.
A used the original Keel framing and B negotiated bit 12.
The receiver checked the decoded bytes after every batch. Zstd used level 6
and a 1 MiB window on Java 8, level 3 and a 4 MiB window on 1.20.1.

| Client | Capture | Batches | A bytes | B bytes | Reduction |
|---|---:|---:|---:|---:|---:|
| 1.7.10 Forge | 1 | 599 | 9,097 | 4,992 | 45.12% |
| 1.7.10 Forge | 2 | 597 | 9,084 | 4,983 | 45.15% |
| 1.12.1 Forge | 1 | 330 | 9,177 | 5,703 | 37.86% |
| 1.12.1 Forge | 2 | 256 | 6,287 | 2,860 | 54.51% |
| 1.16.5 Fabric | 1 | 238 | 5,878 | 2,574 | 56.21% |
| 1.16.5 Fabric | 2 | 257 | 6,480 | 2,952 | 54.44% |
| 1.20.1 Fabric | 1 | 303 | 4,974 | 3,380 | 32.05% |
| 1.20.1 Fabric | 2 | 301 | 4,950 | 3,360 | 32.12% |

These are encoded client stream bytes, including the switch byte for B.
They exclude the hellos, Keel control messages outside the packet trace,
transport headers, retransmissions and acknowledgements. The percentages
compare the two Keel encodings. They do not predict the
five-second vanilla estimate or total UDP savings. For repeatable comparisons
use [keel-trace bench](../measurement.md) on client recordings.

## Additional replay coverage

One existing server-side recording per build provided a secondary check
across all 15 targets. These use **inbound read groups**, which can merge
multiple client flushes. Treat the numbers as codec comparisons on those
groups. They are separate from the client-side measurements above.

| Target | Read groups | Previous bytes | Compact bytes | Reduction |
|---|---:|---:|---:|---:|
| 1.7.10-forge | 179 | 2,554 | 1,364 | 46.59% |
| 1.12.1-forge | 65 | 1,553 | 860 | 44.62% |
| 1.12.2-forge | 65 | 1,596 | 938 | 41.23% |
| 1.16.5-fabric | 55 | 1,301 | 636 | 51.11% |
| 1.16.5-forge | 75 | 1,731 | 954 | 44.89% |
| 1.20.1-fabric | 51 | 960 | 589 | 38.65% |
| 1.20.1-forge | 72 | 1,416 | 871 | 38.49% |
| 1.20.1-neoforge | 72 | 1,417 | 871 | 38.53% |
| 1.21.1-fabric | 147 | 2,120 | 1,309 | 38.25% |
| 1.21.1-forge | 164 | 2,136 | 1,357 | 36.47% |
| 1.21.1-neoforge | 119 | 2,317 | 1,819 | 21.49% |
| 26.2-fabric | 412 | 3,058 | 1,562 | 48.92% |
| 26.3-fabric | 387 | 2,754 | 1,368 | 50.33% |
| 26.4-fabric | 382 | 2,599 | 1,277 | 50.87% |
| 26.4-neoforge | 394 | 3,555 | 2,269 | 36.17% |

The compact history stores 100 bytes of batch data, four lengths and a
switch flag at each endpoint. This excludes allocator overhead and the
session's own fields. The common path uses no timer and waits for no
additional client writes.

## Compatibility checks

Both builds completed QUIC sessions on all four targets. A new 1.7.10 client
joined the previous server and a previous 1.12.1 client joined the new server.
Both used the original framing. Streaming TCP completed on Fabric 1.16.5 and
1.20.1. On 1.20.1, one new and one previous build run timed out before the
TCP upgrade completed. A repeat with the new build joined and teleported.
The cause of those login timeouts remains unresolved. Forge terrain TCP on
1.7.10 and 1.12.x never uses the stream hello and retains its existing framing.
