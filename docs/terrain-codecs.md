# Negotiated terrain prediction

Heightmap prediction operates on clientbound [chunk records](protocol.md#chunk-records)
before streaming compression and requires negotiated chunk cache (`0x01`).
It preserves the vanilla packet, the manifest, the on-disk format and the
session dictionary insertion order. Without heightmap negotiation the
original record encoding applies. As before,
unsupported game layouts bypass chunk encoding.

## P0: row-aware heightmaps (`0x04`)

With `CAPABILITY_HEIGHTMAP`, the high two bits of the record's big-endian
`count:u16` can describe the first literal. Bit 13 is reserved for compact
revisits and cannot be set with these flags. The low 13 bits are a part
count in 1..512. `0x0000` means ordinary, `0x8000` means predicted 1.21.1
and `0xc000` means predicted 26.3. Reject `0x4000` and any flags without
negotiation. There are no additional bytes or changes to part descriptors.

Prediction requires part zero to be a plain, non-persistent, token-zero
literal containing exactly the packet ID VarInt, chunk x and z (two i32),
heightmaps and section byte count VarInt. The section count in bytes cannot
exceed the remaining reconstructed packet size. Parse only inside this
literal (at most 4096 bytes). Use nonnegative VarInts of at most five bytes.

- 1.21.1: an unnamed NBT compound (10) containing long arrays (12), each
  with a u16 byte length, name bytes, i32 word count and big-endian words.
  End with tag zero.
- 26.3: a VarInt map count followed by that many numeric ID VarInts, each
  followed by a VarInt word count and big-endian words.

Require at least one array of 37 words. Transform **all** such arrays,
leaving other arrays, names, IDs and lengths verbatim. A split header, a
header with no such arrays or an exact reference uses no flags. Validate
each count against the available input before advancing. No offsets or
counts provided by the wire are used to allocate prediction state.

Each array starts a fresh 16 by 16 grid. Scan 256 nine-bit values, seven
per word from the least significant end, with four in the last word. Keep
all unused bits unchanged. For x > 0 predict the preceding sample; for x = 0
predict the previous row's first sample, initially zero. Reduce actual minus
prediction modulo 512 to [-256, 255], then zigzag to [0, 511] and replace the
field. To invert, add `(field >>> 1) ^ -(field & 1)` to the prediction modulo
512. Predict from **original** samples in both directions. The size stays
the same; the intended gain is in the outer compressor, not `savedBytes`.

Only the transmitted copy changes. Undo prediction before FIFO insertion,
CRC32 and delivery. A later reference returns the original bytes directly.
As for ordinary records, reject malformed data or checksum failure and close
without delivering the packet or updating the persistent snapshot.
