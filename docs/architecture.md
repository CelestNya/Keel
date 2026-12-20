# Architecture

NetTest keeps everything that does not depend on Minecraft out of the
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
│ native/nettest-jni   handles, panic guard, log bridge, callbacks     │
│ native/nettest-core  protocol · codec · sans-IO session · QUIC       │
└──────────────────────────────────────────────────────────────────────┘
```

## Fabric 1.21.1 data path

```
Minecraft packet handlers ↔ vanilla framing, compression and encryption
                          ↔ QuicChannel ↔ NativeSession (identity frames)
                          ↔ one bidirectional QUIC stream
```

The channel copies borrowed JNI buffers before returning from native callbacks.
Its Netty event loop serializes session operations and pipeline events, including
manual reads while auto-read is disabled. The transport limits queued writes to
16 MiB per peer, charging at least 256 bytes per write. The Java side also limits
queued callbacks and paused reads. Exceeding a limit disconnects the slow peer.

Both ends use identity frames. The zstd codec remains available to native sessions
for testing. Integrating it requires replacing vanilla compression and placing the
codec before encryption on outbound data. TCP uses the original Minecraft pipeline.

## Connection setup

**Server.** After TCP bind, the mod uses the actual bound address and port to open
a QUIC endpoint. Each accepted stream uses the TCP bootstrap's child event loop
group and channel initializer. A valid NetTest hello is required before creating
a game connection. Stopping the listener closes its QUIC endpoints too.

**Client.** The client sends its NetTest hello immediately. The combined QUIC and
NetTest handshake has a deadline of `connect.quicTimeoutMillis` (default 1500 ms).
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
to load, NetTest disables itself.

## Repository layout

| Path | Contents |
|------|----------|
| `native/crates/nettest-core` | Wire protocol, codec, sans-IO session, QUIC transport |
| `native/crates/nettest-jni`  | JNI bindings (`cdylib`) |
| `native/crates/nettest-tools` | Weak-network simulator, trace reader and benchmark (not shipped in the mod) |
| `native/build.gradle.kts`    | Builds the library and stages it as `natives/<os>-<arch>/` resources |
| `java/core`                  | Loader-independent runtime, Java 8 |
| `java/netty`                 | Netty integration, Java 8 |
| `platform/modern`            | Stonecutter project for Minecraft 1.14+ |
| `build-logic`                | Gradle convention plugins |
