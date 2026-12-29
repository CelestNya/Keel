# Forge TCP and sparse update measurements

[Transport support](../support.md#transport-features) · [Protocol](../protocol.md#sparse-updates)

The comparisons below isolate one change at a time. Percentages use
`100 × (1 − after / before)` on application stream bytes. Do not add these
percentages or apply them to an entire modpack. No step measures IP overhead,
machine tick time, or the cost of the additional per-connection history.

## Streaming on Forge TCP

We passed 121,778 clientbound packets through the two Forge TCP pipelines on
macOS ARM64. The input came from a **1.21.1** test recording with all
`level_chunk_with_light` and `light_update` packets excluded. Both runs used
the original 6,628 nonempty flushes. We treated the remaining packets as
opaque bytes and checked each decoded packet against the input. Neither
play transforms nor terrain caching contributed to this comparison.

| Framing and compression | Previous TCP bytes | Streaming bytes | Reduction |
|---|---:|---:|---:|
| 1.7.10, Netty 4.0.10 | 1,330,432 | 829,559 | 37.65% |
| 1.12.2, Netty 4.1.9 | 1,328,279 | 829,561 | 37.55% |

The control uses Minecraft lengths and, on 1.12.2, per-packet zlib with a
256-byte threshold. Streaming uses level 6, a 1 MiB window, and includes
the extra registration bytes and both stream hellos. This is a compression
replay. It does not reproduce the packet mix or login of either older game.

The automated test also sends 32 synthetic 512-byte records for 64 ticks.
Each has a different stable random body and one changing byte. This
deliberately repetitive workload dropped from 1,052,672 to 21,525 bytes
on 1.7.10 and from 1,079,296 to 21,527 on 1.12.2. The same tests passed
on macOS ARM64 and Linux x86-64. They cover fragmented input, a read
spanning the upgrade, bidirectional traffic, a 700,000-byte packet,
old registration markers and incompatible windows.

## Block entity replay

On Linux x86-64 a QUIC probe joined an isolated Fabric 1.21.1 server.
We placed 32 oak signs and changed a six-digit counter on each sign
90 times with `data merge block` at approximately 105 ms intervals.
We extracted all 2,912 outbound `block_entity_data` packets (694,240 bytes)
and replayed their 91 nonempty flushes separately from other traffic.
The sender produced 2,816 patches. Every reconstructed packet matched.

| Zstd settings | Zstd alone | With sparse updates | Reduction |
|---|---:|---:|---:|
| Level 6, 1 MiB | 5,621 B | 2,000 B | 64.42% |
| Level 3, 4 MiB | 6,960 B | 2,151 B | 69.09% |

These are the bytes for the sign updates alone. The two rows use the same
recording with different compressor settings. Minecraft 1.7.10 updates
with embedded compression may have far fewer matching bytes.

## Synthetic update controls

The tests send 48 updates per flush for 96 flushes. Each update contains
an address, an incrementing integer and a stable 384-byte array. The
NBT fixture encodes a named compound with an integer and a byte array.
The custom payload fixture uses the channel `demo:power`. Each row compares
the same packets with and without [sparse updates](../protocol.md#sparse-updates)
before streaming Zstd. Both sides count the same 15-byte codec hello in
the update replays. We compare every reconstructed play packet byte for byte.

| Update and stable array | Level 6, 1 MiB (bytes) | Level 3, 4 MiB (bytes) |
|---|---:|---:|
| NBT, random | 25,915 → 20,533 | 26,966 → 20,465 |
| NBT, mostly zero | 13,193 → 5,044 | 16,783 → 4,641 |
| Mod payload, random | 29,165 → 20,512 | 32,570 → 20,511 |
| Mod payload, mostly zero | 13,172 → 4,970 | 16,712 → 5,088 |

For controls, we repeated identical packets and separately replaced the
array with fresh random bytes at every tick. Both controls produced
exactly the same stream sizes with and without the feature. Seeding a
slot on an identical repeat initially increased the stream size, so the
sender now waits for a sparse change. Short sequences, collisions or a
change in traffic pattern can still cost bytes. No actual industrial mod
channel was present in the test recording.

## Run the synthetic comparisons

```sh
./gradlew :platform:legacy:1.7.10-forge:test --tests '*ForgeStreamTest' \
  :platform:legacy:1.12.2-forge:test --tests '*ForgeStreamTest' \
  :java:netty:test --tests '*UpdateDeltaTest'
```

The Gradle test XML contains the byte counts. The two local recordings
are excluded from the repository.
