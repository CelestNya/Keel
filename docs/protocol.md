# Keel wire protocol (revision 2)

The protocol runs on top of a reliable, ordered byte stream: a TCP connection or the
single bidirectional stream of a QUIC connection (ALPN `keel/2`). The reference
implementation lives in `native/crates/keel-core/src/protocol`.

The Keel ALPN and hello magic replace the prototype identifiers. Older peers
fall back to vanilla TCP. The capture file format remains unchanged.

All integers are big-endian unless noted otherwise. `VarInt` uses Minecraft's
encoding (unsigned LEB128, at most 5 bytes).

## Handshake

The client sends its hello first. The protocol permits optimistic data. The Fabric
1.21.1 client waits for an accepted reply before handing the channel to Minecraft
so that a failed negotiation can still fall back to TCP.

Revision 2 uses streaming zstd in both directions on Fabric. Each side advertises
its own encoder parameters. Identity remains available to library users. Revision
1 peers cannot negotiate the new ALPN and use vanilla TCP instead.

```
ClientHello := magic "\0KEL" | version:u16 | capabilities:u32 | codec | ext_len:u16 | ext
ServerHello := status:u8     | version:u16 | capabilities:u32 | codec | ext_len:u16 | ext
codec       := algorithm:u8 | level:i8 | window_log:u8
```

- `magic` starts with `0x00`. No vanilla connection can start with that byte: a
  handshake starts with a non-zero VarInt length, and the legacy ping starts with
  `0xFE`. The server can therefore classify a TCP connection from its first byte.
- `codec` describes how the **sender** compresses its own frames. Each direction is
  configured independently.
  - `algorithm` is `0` (identity) or `1` (zstd).
  - For zstd, `level` is in `-7..=19` and `window_log` in `10..=27`.
- The server rejects the client's codec (`status = 2`) if `window_log` exceeds its
  memory limit. A version it does not speak gets `status = 1`. Every status other
  than `0` (accepted) ends the session after the reply is sent.
- No capability bits are defined yet. `ext` is reserved for future revisions and
  must be ignored.

## Frames

```
Frame := length:VarInt | kind:u8 | body[length - 1]
```

| kind | name | body |
|------|------|------|
| `0x01` | DATA | One batch of Minecraft bytes, encoded with the sender's codec |

- A frame is at most 8 MiB long.
- Unknown kinds are a protocol error.

### Batches and compression

- A batch is the Minecraft byte stream (vanilla-framed packets) written between two
  flushes. The channel may split a flush into several batches.
- The uncompressed size of a batch is limited to 4 MiB; encoders split larger writes.
- With zstd, each direction is **one never-ending zstd stream**. Every batch ends with
  a flush (`ZSTD_e_flush`), so the receiver can decode it immediately while later
  batches can still reference earlier data. Frames therefore have to be decoded
  strictly in order. The decoder rejects more than 16 MiB of buffered output
  across batches, including multiple frames delivered by one transport read.

## Security

QUIC provides TLS 1.3, but Minecraft servers have no certificate identity. Clients
accept any certificate and verify only the handshake signatures.

Online-mode sessions therefore still rely on **Minecraft's own login encryption** for
protection against an active man-in-the-middle. Keel retains the vanilla key exchange. The
key response is the last cleartext client batch. At the vanilla encryption
transition, each direction starts applying Minecraft's AES-CFB8 cipher to all
subsequent Keel frame bytes, including length and kind. Receivers decrypt
before parsing frames. Compression contexts continue across the transition.
No TLS exporter binding is negotiated.

Offline-mode servers are as unprotected as they are in vanilla.
