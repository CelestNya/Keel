# Measuring network behaviour

Keel's optimizations are judged by measurements, not guesses. This page covers
the three tools: live statistics in the game, packet traces with an offline
benchmark, and a weak-network simulator.

## Live statistics

Every remote connection (QUIC or TCP) is measured on three layers:

| Layer | Meaning | Where |
|-------|---------|-------|
| packets | Uncompressed packet bytes per packet type, before vanilla compression | `/keel packets` |
| stream | Keel hello and encoded frames on QUIC, vanilla stream bytes on TCP | F3, `/keel stats` |
| transport | QUIC only: RTT, loss, congestion window, path MTU and UDP bytes | F3, `/keel stats` |

**Client.** The F3 screen shows connection statistics while connected to a server.

```
Keel QUIC: rx 61.2 KiB/s tx 2.1 KiB/s | rx stream ratio 21.5% | REC
QUIC rtt 112.4 ms (min 102.9) loss 3.17% cwnd 2.84 KiB mtu 1452 | udp rx 70.3 KiB/s tx 4.0 KiB/s
```

The stream ratio compares received stream bytes with uncompressed packet bytes.
`REC` appears while a trace is recorded.

**Server.** Operators (permission level 2) can use:

- `/keel stats`: per player, the transport, the connection age, stream totals and average rates, plus QUIC path statistics.
- `/keel packets [sent|received]`: the packet types with the most uncompressed bytes since startup, across all connections.

QUIC counts a packet as lost when it is declared lost, including spurious
declarations, so its loss rate can exceed the rate a simulator was set to.

## Measuring chunk deduplication

After the first eligible chunk, F3 and `/keel stats` report the fraction of
semantic ranges sent by reference, the number resolved from the login
snapshot (`disk`), net savings before framing and zstd, and session FIFO
payload. Savings subtract both chunk record overhead and the upload
manifest, including its marker. They can be negative. The disk
counter counts references, including repeated uses of one snapshot entry.

For a cold/warm comparison, use a fresh test game directory, join a server,
visit the test area, disconnect normally and rejoin with the same profile.
Compare downlink and uplink separately. A manifest adds up to 8 KiB of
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

### Local replay example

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
| Warm, variety and recency | 2,282,831 | 8,211 | 2,291,042 |

This route was also used to tune selection. A login in an unrelated region
can pay the manifest cost without reusing any of the advertised ranges.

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

BBR finished faster in this burst test and sent more bytes. CUBIC remains
the default. Random loss excludes queue drops, and reordered packets can be
declared lost by QUIC. Scheduling varies between runs. This test does not
measure multiplayer fairness, game latency or sustained throughput.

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
