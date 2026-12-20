# Keel wire protocol (revision 4)

Keel carries one ordered byte stream over QUIC (ALPN `keel/4`). The Fabric
TCP fallback uses the vanilla protocol. Framing lives in `keel-core/src/protocol`
and transport handoff in `keel-core/src/quic/recovery`.

The Keel ALPN and hello magic replace the prototype identifiers. Older peers
fall back to vanilla TCP. The capture file format remains unchanged.

All integers are big-endian unless noted otherwise. `VarInt` uses Minecraft's
encoding (unsigned LEB128, at most 5 bytes).

## QUIC stream preface

Each physical connection carries one client-opened bidirectional stream.
A new session starts with one zero byte followed by the original Keel hello.
A replacement uses the following exchange before resuming game bytes.

```text
client → server    0x01 | id[16] | request:Proof
server → client    reply:Proof
client → server    0x02
Proof := generation:u64 | received:u64 | tag[32]
```

All exporter contexts are empty. The original TLS channel supplies the
16-byte ID (`EXPORTER-Keel-v4-session-id`) and a 32-byte key
(`EXPORTER-Keel-v4-session-key`). The replacement TLS channel supplies the
32-byte binding (`EXPORTER-Keel-v4-replacement`). Both sides compute
`HMAC-SHA256(key, role || binding || generation || received)` with role byte
1 for requests and 2 for replies. The key stays in memory. Generation starts
at 1 and increases for each new attempt. The reply echoes the request generation.

The server authenticates the request and checks freshness before routing it
to the original session. The client verifies the reply before confirming.
An abandoned attempt cannot deliver game bytes. Each endpoint resumes sending
at the received offset advertised by the other endpoint. Prefaces and proofs
are excluded from offsets. Only contiguous bytes handed to the listener count.
The sender replays the missing suffix of the already encoded stream, then the
pending write and queued writes. No new hello, compression reset or cipher
reset occurs. The replay window is 2 MiB per direction.

### Optional progress reports

After delivering at least another 64 KiB on a path, a receiver may send
a QUIC DATAGRAM containing the cumulative logical receive offset as one
big-endian unsigned 64-bit integer. This permits early release of the
confirmed prefix. Ignore other lengths and offsets outside the retained
range. Reports are scoped to the current physical connection. They never
advance a receive cursor or replace the authenticated resume exchange.
Lost reports delay reclamation until a later report or window eviction.

## Handshake

The client sends its hello first. The protocol permits optimistic data. The Fabric
1.21.1 client waits for an accepted reply before handing the channel to Minecraft
so that a failed negotiation can still fall back to TCP.

Revision 4 uses streaming zstd in both directions on Fabric. Each side advertises
its own encoder parameters. Identity remains available to library users. Older
peers cannot negotiate the new ALPN and use vanilla TCP instead.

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
- The client offers a bit mask. The server returns its intersection with local
  support. Only agreed features apply after acceptance. Bit 0 (`0x00000001`)
  enables clientbound chunk records. Earlier revision 4 peers send zero and
  keep the original framing. Ignore unknown bits and `ext`.

## Frames

```
Frame := length:VarInt | kind:u8 | body[length - 1]
```

| kind | name | body |
|------|------|------|
| `0x01` | DATA | One batch of Minecraft bytes, encoded with the sender's codec |
| `0x02` | RAW | 1 to 16 uncompressed Minecraft stream bytes |

- A frame is at most 8 MiB long.
- Unknown kinds are a protocol error.

### Batches and compression

- A batch contains vanilla-framed stream bytes. Keel combines adjacent flushes
  within the same event-loop turn or inbound read, up to 32 requests. A flush
  may still produce several batches.
- Batches of at most 16 bytes use RAW. They bypass both zstd contexts, leaving
  the compression history for subsequent DATA frames unchanged.
- The uncompressed size of a batch is limited to 4 MiB; encoders split larger writes.
- With zstd, each direction is **one never-ending zstd stream**. Every batch ends with
  a flush (`ZSTD_e_flush`), so the receiver can decode it immediately while later
  batches can still reference earlier data. Frames therefore have to be decoded
  strictly in order. The decoder rejects more than 16 MiB of buffered output
  across batches, including multiple frames delivered by one transport read.

## Chunk records

With capability bit 0, an eligible clientbound chunk packet can be replaced
inside its normal Minecraft length prefix. The transform runs before zstd.
The outer length counts the encoded record. All other packets pass through.

```text
record := FF FF FF FF 0F | size:u32 | crc32:u32 | token[count]:u32 | literals
count  := ceil(size / 4096)
```

The marker encodes invalid packet ID -1. Size is the original packet length
including its ID and excluding the outer length. CRC32 (IEEE) covers the
same bytes. Size must be between 1024 and 524288 inclusive. Split at every
4096 bytes starting at the packet ID. The final block may be shorter.

Process tokens left to right. Zero consumes the next block from the packed
literal section and stores it in slot `next % 2048` with ID `next`. Start
at 1 and increment after each insertion, wrapping from 2147483647 to 1.
A positive reference retrieves the exact ID from its slot without changing
the dictionary. Encoders must check byte equality before emitting a reference.
A checksum provides a consistency check only.

Close on a missing ID, wrong block length, truncated or trailing data,
checksum mismatch or more than 16 MiB of reconstructed chunk bytes in a
single Netty read cycle. The receiver releases no partial packet. Falling
back mid-session would leave the two dictionaries out of sync.

## Security

QUIC provides TLS 1.3, but Minecraft servers have no certificate identity. Clients
accept any certificate and verify only the handshake signatures.

Online-mode sessions therefore still rely on **Minecraft's own login encryption** for
protection against an active man-in-the-middle. Keel retains the vanilla key exchange. The
key response is the last cleartext client batch. At the vanilla encryption
transition, each direction starts applying Minecraft's AES-CFB8 cipher to all
subsequent Keel frame bytes, including length and kind. Receivers decrypt
before parsing frames. Compression contexts continue across the transition.
The replacement proof establishes continuity with the original TLS peer.
It does not authenticate the initial server certificate or replace Minecraft
login authentication. An attacker controlling the initial transport remains
in the trust boundary. Recovery does not bind TLS to the Minecraft shared secret.

Offline-mode servers are as unprotected as they are in vanilla.
