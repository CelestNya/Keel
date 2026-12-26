# Terrain delivery experiments on Fabric 26.3

Exploratory measurements, **not** changes to the shipping protocol or defaults.
The local build included the 26.3 port. The test world used normal terrain,
seed 74103, view distance 7, simulation distance 4, one creative player,
BBR, chunk prioritization and compression level 3. The headless client used
a new connection with no disk snapshot for each run. No graphics or meshing
were involved. The server stayed running between the timed logins.

## Cold terrain: same-packet replay

Capture the first 265 distinct full chunks at spawn after the server has
generated the area. This models terrain new to the client, not generation
time. Replay only those packets in delivery order, with a fresh session
dictionary, no previously advertised sections and a 4 MiB zstd window.
Each group of 2 or 9 Minecraft length-prefixed packets is one native session
write; the final group can be shorter. Numbers are bytes after compression,
excluding the hello, other game packets, QUIC and UDP headers. The input
was 9,142,779 bytes before length framing. These are not F3 estimates.

| Encoding | Groups of 2 | Groups of 9 |
| --- | ---: | ---: |
| Raw chunk packets + zstd 3 | 1,390,375 | 1,391,216 |
| Current Keel + zstd 3 | 849,715 | 844,669 |
| Height delta, previous sample + zstd 3 | 825,082 | 819,735 |
| Height delta, row start from above + zstd 3 | 821,496 | 816,178 |
| Light XOR, previous 128 bytes + zstd 3 | 893,588 | 888,149 |
| Light XOR, previous 8 bytes + zstd 3 | 890,848 | 885,144 |
| Current Keel + zstd 6 | 806,638 | 803,231 |
| Row-aware height delta + zstd 6 | 781,861 | 778,453 |

The prototype transformed the packet before `ChunkEncoder`. For each
37-long heightmap, unpack 256 nine-bit heights (seven per long, low bits
first). Predict from the previous height, except in column zero where the
predictor is the first height of the previous row, initially zero. Map
signed differences modulo 512 into [-256, 255], zigzag encode, and repack
without changing padding. Inverse transform bytes were checked against
every original packet before replay. The XOR experiments likewise checked
the inverse on each 2048-byte light layer. This does not test a negotiated
receiver implementation. The replay had no extra negotiation or mode bytes.

For groups of 9 with row prediction, three timings of the native write calls
alone were 4.85/4.85/4.96 ms at level 3 and 16.38/16.29/16.48 ms at level 6
for all 265 chunks. These exclude Java transforms, decoding and networking.
Do not infer a whole-server CPU multiplier. Keep level 3 as the default.
Test more seeds, dimensions, nonstandard world heights and block entities
before adopting a new negotiated format. Preserve the original checksum
semantics and cache identities, and fall back for unknown layouts.

## Flight: scheduling model, not a network test

Start with the initial view delivered. Move 3 blocks/tick for 400 ticks,
then allow 80 ticks to drain. Use the 26.3 view shape at radius 7, current
`ChunkMotion` and `ChunkPriority`, 80 ms RTT input, fixed look (+Z), and
distance ordering every eighth constrained selection. Assume 2 ticks from
send to arrival. Readiness is a fixed delay from entering the view, not a
measured distribution. Rank ready candidates up to a fixed quota; the
model does not simulate BBR, server ticks under load or actual client ACKs.

Candidate: defer pending chunks behind the direction of travel outside
the central 7x7 if advancing two chunks along the route would remove them
from the view. Wait at most ten ticks from readiness. Use the known motion
of the synthetic route; this is optimistic about turn detection. Stop
deferring when stationary. For a single turn/reversal, suppress deferral
for the first five ticks after the turn. For repeated reversals, switch
direction immediately. Count only sends after the initial view, including
drain. All rows below use a quota of 9.

| Route | Ready delay, ticks | Sends current / candidate | Out of view within 2 ticks of send, current / candidate |
| --- | ---: | ---: | ---: |
| Straight | 0 | 1275 / 1275 | 0 / 0 |
| Diagonal | 0 | 1431 / 1431 | 0 / 0 |
| Single right angle | 0 | 1292 / 1292 | 4 / 4 |
| Single reversal | 0 | 1284 / 1284 | 9 / 9 |
| Reverse every 40 ticks | 0 | 1320 / 1320 | 45 / 45 |
| Straight | 8 | 1275 / 1275 | 0 / 0 |
| Reverse every 40 ticks | 8 | 1207 / 1071 | 40 / 8 |

The final case increased mean missing in-view chunks from 27.21 to 27.93.
Neither policy missed the player's center chunk on entry in these runs.
This is not evidence that 11.3% of wire bytes would be saved: repeated
chunks can be inexpensive references. Measure real flight with fixed routes,
movement jitter, turns, landings, distant visibility and a final drain.
Only delay candidates before vanilla removes them from `pendingChunks`;
never discard a committed batch, a dictionary entry or a compressed frame.

## Interactive load: local 26.3 QUIC server

`keel-netsim`: 2 Mbit/s each way, 40 ms one-way delay, 48 KiB queues,
no injected jitter or random loss. Restart the proxy between runs. Start
the clock at the initial position packet, stop loading time at chunk 265,
and drain outstanding responses. Request a fixed desired chunks/tick value
in each batch ACK, not a hard server limit. Play pings every 100 ms;
every other ping also sends a sequenced `ABORT_DESTROY_BLOCK` at the
block below the player. Match cumulative `ClientboundBlockChangedAckPacket`
sequence numbers to action send times on the same client clock. The ACK
includes tick processing, not successful destruction, placement or damage.

| Seed | Desired | Load ms | Ping P95 ms | ACK samples | ACK P50 ms | ACK P95 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 11 | 9 | 4028 | 158 | 20 | 133 | 221 |
| 11 | 3 | 4582 | 122 | 23 | 108 | 144 |
| 11 | 2 | 6685 | 113 | 33 | 113 | 140 |
| 12 | 3 | 4574 | 121 | 23 | 111 | 121 |
| 12 | 2 | 6691 | 114 | 33 | 113 | 143 |
| 12 | 9 | 3779 | 161 | 19 | 129 | 174 |
| 13 | 2 | 6691 | 113 | 33 | 115 | 140 |
| 13 | 9 | 3997 | 167 | 20 | 132 | 166 |
| 13 | 3 | 4601 | 133 | 23 | 123 | 136 |

Compare medians of per-run percentiles, not pooled samples. These small
trials motivate testing an interaction-aware terrain byte budget, not a
fixed quota. Keep nearby chunks progressing. Measure actual block changes,
attack feedback, tick duration and queue delay separately. The current
ordered stream cannot let later writes overtake already committed terrain.

## Implementation follow-up

Unlike the prototypes above, the final heightmap encoder preserves the original
header in the FIFO and checksums the original packet. Replaying the same 265
chunks through the Java encoder and decoder restored every byte. At zstd 3,
groups of nine went from 844,669 to 816,349 bytes (-3.35%); groups of two from
849,715 to 821,687. An adjacent-chunk patch search increased the former to
817,475 even after filtering flat light layers. It was removed.

With the implemented flight detector, two steady ticks and the eight-tick
readiness model, the repeated reversals at quota 9 sent 1,127 instead of
1,207 chunks. Expirations within two ticks fell from 40 to zero. Mean missing
in-view chunks rose from 27.21 to 27.30. Straight flight still sent 1,275
in both cases. The simulation is not an in-game elytra bandwidth measurement.

The block ACK experiment above was repeated with desired quota 9. With
heightmap prediction, the median of three runs with interaction protection
off/on was 174/157 ms ACK P95, 166/134 ms ping P95 and 3805/4023 ms to load.
An earlier feedback rule could self-throttle to a single chunk per tick;
the final version allows a small probe on a clear path.

An experimental second QUIC terrain stream reduced median load time slightly
but did not consistently improve ACK P95 (137/139 ms off/on over six pairs
without injected loss; 217.5/216.5 ms over four pairs with 1% loss). It was
removed rather than shipping extra framing and replay state.

After removal, with interaction protection enabled, four alternating pairs
using 1% loss, up to 4 ms jitter and seeds 21-24 compared adaptive zstd off/on.
All runs delivered 265 distinct chunks. Median client UDP receive bytes were
925,921/885,901.5 (-4.32%). These totals include login and unrelated game
traffic. They are not directly additive with the isolated heightmap savings.
Adaptive compression remains opt-in due to its CPU and memory costs.
