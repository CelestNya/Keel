# Adaptive terrain compression

Off by default. This is a server-side choice for an individual terrain write,
not a change to the configured compression level. The [26.3 terrain replay](terrain-research-26.3.md)
found about 5% fewer bytes at level 6 than level 3 on cold chunks, with
substantially higher encode time. Those were fixed-level runs, not measurements
of this policy. Splitting histories can cost bytes, especially on repeated
terrain that moves between levels.

## Integration

1. Use `keel_core::session::CAPABILITY_ADAPTIVE_COMPRESSION` (mask **16**, Java
   `0x10`) in `SessionConfig.capabilities`. OR it into the existing
   `NativeSession.create` offer on a supporting client and on an enabled server.
   Do not replace the cache/play bits. No hello version or codec change.
2. The server returns the bit only when both sides offered it and the **server**
   codec is zstd level 3. Identity and all other levels, including 0, keep their
   configured behavior. The client's own outbound level is independent.
3. Bind `pub fn set_bandwidth_limited(&mut self, limited: bool)` on
   `keel_core::session::Session` (also available on the split `Encoder`). A JNI
   bridge can use `sessionSetBandwidthLimited(long handle, boolean limited)`
   with descriptor `(JZ)V`. This method returns `()`, sends nothing and is a
   no-op for clients, unestablished sessions and unnegotiated connections.
4. On the server event loop, after gathering the actual terrain batch and
   immediately before **each** corresponding native `write`, pass the current
   bandwidth-limited signal. Do this on both direct and gathered write paths.
   Do not set it when merely enqueueing a packet. No hint is needed for other
   traffic. Rust does not inspect packets or sample QUIC.

```rust
if terrain && session.capabilities() & CAPABILITY_ADAPTIVE_COMPRESSION != 0 {
    session.set_bandwidth_limited(limited);
}
session.write(batch)?;
```

## Selection and limits

- `true` applies only to the next write and expires after 250 ms idle. `false`
  cancels it. Even empty, RAW or ineligible writes consume the hint. Without a
  fresh hint the next write uses the ordinary path, without an idle timer task.
- Only 4 KiB through 512 KiB inclusive can use level 6. Larger writes use the
  existing level-3 path, including normal 4 MiB splitting. No trial encoding,
  queuing or reordering.
- Time the high encode including first context creation and flush. More than
  2 ms elapsed suppresses level 6 for one second, even with repeated hints.
  A fresh eligible hint can then retry. This is feedback, not a hard deadline:
  the current write always finishes. Thresholds are initial policy choices.
- At most one extra compressor (created on first use) and one extra decoder
  per negotiated connection. The extra window log is `min(server_window_log, 22)`
  (at most 4 MiB of history, plus zstd workspace), subject to the client's
  existing window limit. Both histories live until disconnect, not per switch.
  There is one shared encode scratch buffer, no retained batch list or workers.

## Wire extension

The linked single-threaded zstd only applies mid-frame level changes in worker
mode, which this build does not enable. A successful `set_parameter` is not
evidence of a change. Ending and restarting the frame would lose history.
Instead, the negotiated clientbound direction has two independently flushed,
never-ended zstd streams on the **same ordered transport**.

- Ordinary DATA (`0x01`), RAW (`0x02`) and all serverbound frames are unchanged.
- Only negotiated high DATA has body `0x06 | flushed level-6 bytes`. The
  selector counts toward the existing frame length and wire statistics.
  Ordinary zstd DATA starts with magic byte `0x28`, then on subsequent writes
  with a block header because the preceding batch was fully flushed. `0x06`
  has reserved block type 3 in bits 1 and 2, so cannot start either. Never
  interpret this prefix on identity data or outside the negotiated direction.
- Decode in arrival order using the selected history only. Neither history
  advances on RAW. High DATA has a 512 KiB decoded limit and shares the same
  16 MiB aggregate output budget as ordinary DATA and RAW.

## Verification

From `native`, run `cargo test -p keel-core` or `cargo test -p keel-core
adaptive_changes_real_bytes -- --nocapture` for the byte comparison. The test
starts level 3 before switching, compares actual DATA bodies with independent
fixed-level streams, and checks decoding across history switches. Its synthetic
palette indices test the mechanism, not expected savings on a live server.
