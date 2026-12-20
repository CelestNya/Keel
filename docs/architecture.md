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
Minecraft packet handlers ↔ vanilla framing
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

## Connection setup

**Server.** After TCP bind, the mod uses the actual bound address and port to open
a QUIC endpoint. Each accepted stream uses the TCP bootstrap's child event loop
group and channel initializer. A valid Keel hello is required before creating
a game connection. Stopping the listener closes its QUIC endpoints too.

**Client.** The client sends its Keel hello immediately. The combined QUIC and
Keel handshake has a deadline of `connect.quicTimeoutMillis` (default 1500 ms).
Only after validating the reply does the channel run Minecraft's initializer and
fire the active event. Earlier failure starts the original TCP bootstrap. Canceling
the attempt closes the selected channel. After game initialization begins, the
connection never switches transports.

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
