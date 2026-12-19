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
│                QUIC channels · SessionCodec · PrefaceDetector ·      │
│                FallbackConnector                                      │
├──────────────────────────────────────────────────────────────────────┤
│ java/core      config · logging facade · native loader · JNI wrappers│
├──────────────────────── JNI (RegisterNatives) ───────────────────────┤
│ native/nettest-jni   handles, panic guard, log bridge, callbacks     │
│ native/nettest-core  protocol · codec · sans-IO session · QUIC       │
└──────────────────────────────────────────────────────────────────────┘
```

## Data path

On a NetTest connection, Minecraft's pipeline stays as it is. NetTest inserts one
codec handler next to the socket and turns off vanilla compression:

```
Minecraft packets ─► encoder ─► prepender ─► [cipher] ─► nettest:codec ─► transport
                                                         (zstd frames)    TCP or QUIC
```

- The **codec** (`NativeSession`, backed by `session::Session` in Rust) batches
  everything written between two flushes, compresses each batch with a long-lived zstd
  context and writes it as one frame.
- The **transport** is either Minecraft's own TCP channel or a `QuicSocketChannel`. The
  latter is a regular Netty `Channel` backed by one bidirectional QUIC stream, so
  Minecraft's channel initializer, and any mixins other mods apply to it, run
  unchanged.

Vanilla login encryption stays enabled and sits outside the codec. That way encrypted
bytes are never handed to the compressor, and online-mode authentication keeps its
protection against a man-in-the-middle (see [protocol.md](protocol.md#security)).

## Connection setup

**Server.** NetTest hooks the TCP listener that both dedicated servers and
"Open to LAN" use. It binds a QUIC endpoint on the same port number and wraps the
child initializer with a `PrefaceDetector`. The detector peeks at the first byte of
each TCP connection: `0x00` is the start of the NetTest magic and switches the
connection to the codec. Any other byte is a vanilla client and is passed through
unchanged.

**Client.** The `FallbackConnector` always tries QUIC first. If the QUIC handshake
fails, or does not finish within `connect.quicTimeoutMillis` (default 1500 ms), it
connects over TCP instead. Minecraft's channel initializer is attached only to the
channel that is finally used, so the game sees a single connection either way.

Servers without NetTest (or behind a UDP-blocking network) never answer the QUIC
handshake, so connecting to them is delayed by the timeout before TCP is used.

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
| `native/build.gradle.kts`    | Builds the library and stages it as `natives/<os>-<arch>/` resources |
| `java/core`                  | Loader-independent runtime, Java 8 |
| `java/netty`                 | Netty integration, Java 8 |
| `platform/modern`            | Stonecutter project for Minecraft 1.14+ |
| `build-logic`                | Gradle convention plugins |
