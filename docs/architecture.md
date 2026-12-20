# Architecture

Keel keeps everything that does not depend on Minecraft out of the
Minecraft-specific code. Only the thin `platform` layer changes between game
versions and mod loaders.

```
┌──────────────────────────────────────────────────────────────────────┐
│ platform/      Stonecutter nodes per <minecraft>-<loader>            │
│                entrypoints + mixins that only delegate               │
├──────────────────────────────────────────────────────────────────────┤
│ java/netty     Netty integration (Java 8, Netty API from Minecraft)  │
│                QuicChannel · FallbackConnector · ConnectionMetrics   │
├──────────────────────────────────────────────────────────────────────┤
│ java/core      config · logging facade · native loader · JNI wrappers│
├──────────────────────── JNI (RegisterNatives) ───────────────────────┤
│ native/keel-jni   handles, panic guard, log bridge, callbacks     │
│ native/keel-core  protocol · codec · sans-IO session · QUIC       │
└──────────────────────────────────────────────────────────────────────┘
```

## Fabric 1.21.1 data path

```
Minecraft packet handlers ↔ optional chunk cache ↔ vanilla framing
                          ↔ QuicChannel ↔ NativeSession (streaming zstd)
                          ↔ Minecraft login ciphers when enabled
                          ↔ one bidirectional QUIC stream
```

The channel copies borrowed JNI buffers before returning from native callbacks.
Its Netty event loop serializes session operations and pipeline events, including
manual reads while auto-read is disabled. The transport limits queued writes to
16 MiB per peer, charging at least 256 bytes per write. The Java side also limits
queued callbacks and paused reads. Exceeding a limit disconnects the slow peer.

The QUIC send window limits unacknowledged data to 1 MiB. Once the native
queue reaches 256 KiB of charged writes, the channel marks itself unwritable
and leaves subsequent buffers in Netty. The write that crosses the threshold
can be larger. Once quinn accepts that batch, a native callback schedules a
retry of already flushed writes on the event loop. No polling is needed.
A flush with more than 16 MiB pending in Netty closes the channel. The
packet-based loss threshold is 12 to tolerate reordering under jitter.

On QUIC the server skips the login compression packet, so neither side installs
vanilla zlib. Netty consolidates up to 32 flushes, draining at read completion,
on the next event-loop task outside reads, on lost writability or on close.
QuicChannel gathers flushed writes up to 256 KiB,
passing larger buffers individually. It hands encoded frames to the transport
before completing writes. The key exchange write can therefore complete in
cleartext before the login listener enables the ciphers for subsequent frames.
TCP uses the original Minecraft pipeline.

## Chunk deduplication

The platform identifies `ClientboundLevelChunkWithLightPacket` by class. The
server records the original bytes and passes the serialized packet to the
cache before length framing. The client restores it immediately after the
vanilla length splitter. Both the Minecraft decoder and trace writer therefore
see the normal packet. The cache never needs to interpret coordinates, NBT,
light arrays or modded registry IDs.

The `dev.keel.netty.chunk` package owns the [record format](protocol.md#chunk-records).
`ChunkEncoder` uses a CRC32 index followed by exact byte comparison.
`ChunkDecoder` validates references, sizes and a packet checksum. Both use
`ChunkDictionary` with the same insertion order. Only literals occupy new
slots. Hits can reference earlier blocks in the current packet. A changed
block travels as a literal unless an identical copy already exists.

The ordered channel owns both the dictionary and its counters. Transport
recovery delivers the missing encoded suffix exactly once, preserving this
order. A new login always starts empty. There is no disk cache or sharing
between players. Each side retains at most 8 MiB of payload per negotiated
connection plus metadata. The server also holds a bounded lookup index.
Servers with many players should include this in their heap budget or set
`chunkCache.enabled=false` before startup.

## Connection setup

**Server.** After TCP bind, the mod uses the actual bound address and port to open
a QUIC endpoint. Each accepted stream uses the TCP bootstrap's child event loop
group and channel initializer. A valid Keel hello is required before creating
a game connection. Stopping the listener closes its QUIC endpoints too.

**Client.** The client sends its Keel hello immediately. The combined QUIC and
Keel handshake has a deadline of `connect.quicTimeoutMillis` (default 1500 ms).
After `connect.tcpDelayMillis` (default 250 ms), or immediately on QUIC
failure, the client starts TCP with a temporary handler. Both candidates use
one event loop. TCP can claim the game initializer at channel activation and
QUIC can claim it after validating the Keel reply. The winner closes the
other channel before Minecraft starts. Cancellation closes both candidates.
A TCP failure leaves a pending QUIC attempt alive until its own deadline.

## Short outages and route changes

The transport requests a QUIC keepalive after 500 ms of inactivity. This adds
idle traffic but can elicit an acknowledgement sooner after an outage. It
does not cap the probe timeout. The transport idle timeout is 8 s.

Once per second an established client asks the OS for the source IP it would
use to reach the server. The temporary UDP socket sends no packets. A source
IP change or return of a previously unavailable route triggers endpoint
rebinding with a fresh ephemeral port. The server allows QUIC path validation
and migration. The same stream, compression history and login state survive.
The native peer address follows the path. Minecraft retains the login address.

The server address and IP family remain fixed. A switch that preserves the
source IP without a sampled outage may rely on ordinary routing and NAT
rebinding. Migration cannot restore an already closed session.

## Session recovery

The Java channel owns the game pipeline, ciphers and streaming codec for the
entire login. The Rust handle owns the outbound queue and publishes statistics.
Both survive loss of a physical QUIC connection. The native task that called
the original listener remains the sole owner of both byte offsets.

```text
                       route change
                     ┌──────────────┐
                     ▼              │
fresh login ─────► active ──────────┘
                     │  ▲
      timeout/reset  │  │ authenticated replacement + replay
                     ▼  │
                  recovering ──────► closed
                       deadline, cancellation or listener shutdown
```

The recovery implementation lives under
[`quic/recovery`](../native/crates/keel-core/src/quic/recovery).

| Module | Responsibility |
| --- | --- |
| `dial.rs` | Client retry budget, backoff and reply verification |
| `accept.rs` | Admission and exclusive handoff to the original task |
| `registry.rs` | Per-listener lookup, generation checks, bounded mailbox and cleanup |
| `auth.rs` | TLS exporter labels, directional proofs and verification |
| `stream.rs` | Delivery cursor, pending write and permit ownership |
| `history.rs` | Bounded byte history and replay position validation |

**Lifetime.** After an idle timeout or stateless reset, an established session
can wait for 15 s by default. Each client attempt has a 2 s budget. Backoff starts at
250 ms and doubles up to 1 s. A valid handoff can arrive before the server
detects the outage. New attempts share the same deadline until confirmation.
Voluntary close, FIN, explicit application close and protocol failures are
terminal. The registry is in memory and scoped to one listening endpoint.

**Limits.** Each sending side keeps up to 2 MiB of recent stream bytes in
addition to its normal send queue. Cumulative progress reports release confirmed
bytes and allow large allocations to shrink after bursts. Setting
`quic.resumeGraceSeconds=0` skips replay storage locally. Each endpoint enforces
its own deadline. New writes during an outage remain subject
to the existing pressure and memory limits. If the requested offset is outside
the retained range, the session cannot continue. No replacement starts a new
Minecraft login or falls back to TCP.

The server keeps the 15 s challenge cadence and allows 30 s for an outstanding
QUIC keepalive reply. TCP keeps vanilla behavior. Minecraft's read and login
deadlines remain independent, so the grace period is an upper bound. Players
remain in the world while suspended and can still take damage.

## Why Rust + JNI

QUIC needs native code on Java 8 regardless (the only pure-Java implementation needs
Java 11+). A single library of our own:

- avoids dependency clashes with other mods that bundle Netty or zstd-jni,
- gives full control over congestion control, datagrams and source-address handling
  on multi-homed servers,
- runs unchanged from Java 8 to the latest JDK.

The JNI layer registers its natives explicitly and caches every class and method ID in
`JNI_OnLoad`. Callbacks from I/O threads therefore never touch a class loader, which
matters under mod loaders. Panics become `NativeException`s, and if the library fails
to load, Keel disables itself.

## Repository layout

| Path | Contents |
|------|----------|
| `native/crates/keel-core` | Wire protocol, codec, sans-IO session, QUIC transport |
| `native/crates/keel-jni`  | JNI bindings (`cdylib`) |
| `native/crates/keel-tools` | Weak-network simulator, trace reader and benchmark (not shipped in the mod) |
| `native/build.gradle.kts`    | Builds the library and stages it as `natives/<os>-<arch>/` resources |
| `java/core`                  | Loader-independent runtime, Java 8 |
| `java/netty`                 | Netty integration, Java 8 |
| `platform/modern`            | Stonecutter project for Minecraft 1.14+ |
| `build-logic`                | Gradle convention plugins |
