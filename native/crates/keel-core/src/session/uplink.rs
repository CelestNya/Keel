//! Short client writes bypass zstd. Separate size classes keep tick markers
//! and acknowledgements from displacing the last movement batch.

use super::{MAX_BATCH_LEN, SessionError};
use crate::codec::{CodecError, Compressor, Decompressor};
use crate::protocol::{ProtocolError, frame::DEFAULT_MAX_FRAME_LEN, varint};

const MAX_SHORT: usize = 48;
const DATA_OFFSET: u32 = 55;

#[derive(Debug)]
pub(super) struct History {
    pub(super) started: bool,
    lengths: [u8; 4],
    bytes: [u8; 100],
}

impl Default for History {
    fn default() -> Self {
        Self {
            started: false,
            lengths: [0; 4],
            bytes: [0; 100],
        }
    }
}

const OFFSETS: [usize; 4] = [0, 4, 20, 52];

fn slot(len: usize) -> usize {
    match len {
        1..=4 => 0,
        5..=16 => 1,
        17..=32 => 2,
        _ => 3,
    }
}

impl History {
    pub(super) fn encode(
        &mut self,
        batch: &[u8],
        codec: &mut Compressor,
        scratch: &mut Vec<u8>,
        out: &mut Vec<u8>,
    ) -> Result<(), SessionError> {
        if !self.started {
            out.push(0);
            self.started = true;
        }
        let len = batch.len();
        if len > MAX_SHORT {
            scratch.clear();
            codec.compress(batch, scratch)?;
            let size = u32::try_from(scratch.len()).expect("bounded batch");
            varint::put(out, size + DATA_OFFSET);
            out.extend_from_slice(scratch);
            return Ok(());
        }
        let index = slot(len);
        let start = OFFSETS[index];
        let prev = &mut self.bytes[start..start + len];
        let mut mask = 0u64;
        if usize::from(self.lengths[index]) == len {
            if prev == batch {
                out.push(u8::try_from(index).expect("four slots"));
                return Ok(());
            }
            for (i, (&a, &b)) in batch.iter().zip(prev.iter()).enumerate() {
                mask |= u64::from(a != b) << i;
            }
        }
        let width = len.div_ceil(8);
        if mask != 0 && width + (mask.count_ones() as usize) < len {
            out.push(4 + u8::try_from(index).expect("four slots"));
            out.extend_from_slice(&mask.to_le_bytes()[..width]);
            while mask != 0 {
                out.push(batch[mask.trailing_zeros() as usize]);
                mask &= mask - 1;
            }
        } else {
            self.lengths[index] = u8::try_from(len).expect("short batch");
            out.push(7 + self.lengths[index]);
            out.extend_from_slice(batch);
        }
        prev.copy_from_slice(batch);
        Ok(())
    }

    // Commit a change only when the entire body has arrived.
    pub(super) fn decode(
        &mut self,
        src: &[u8],
        codec: &mut Decompressor,
        out: &mut Vec<u8>,
        remaining: usize,
    ) -> Result<Option<usize>, SessionError> {
        let Some((code, header)) = varint::decode(src)? else {
            return Ok(None);
        };
        let body = &src[header..];
        if code > DATA_OFFSET {
            let size = (code - DATA_OFFSET) as usize;
            if size > DEFAULT_MAX_FRAME_LEN {
                return Err(ProtocolError::FrameTooLarge {
                    size,
                    limit: DEFAULT_MAX_FRAME_LEN,
                }
                .into());
            }
            let Some(data) = body.get(..size) else {
                return Ok(None);
            };
            codec.decompress(data, out, remaining.min(MAX_BATCH_LEN))?;
            return Ok(Some(header + size));
        }
        let (index, len) = if code < 8 {
            let index = (code & 3) as usize;
            (index, usize::from(self.lengths[index]))
        } else {
            let len = (code - 7) as usize;
            (slot(len), len)
        };
        if len == 0 {
            return Err(ProtocolError::Malformed("missing uplink history").into());
        }
        if len > remaining {
            return Err(CodecError::OutputLimit { limit: remaining }.into());
        }
        let start = OFFSETS[index];
        let prev = &mut self.bytes[start..start + len];
        let size = if code >= 8 {
            let Some(data) = body.get(..len) else {
                return Ok(None);
            };
            prev.copy_from_slice(data);
            self.lengths[index] = u8::try_from(len).expect("short batch");
            len
        } else if code >= 4 {
            let width = len.div_ceil(8);
            let Some(bits) = body.get(..width) else {
                return Ok(None);
            };
            let mut bytes = [0; 8];
            bytes[..width].copy_from_slice(bits);
            let mut mask = u64::from_le_bytes(bytes);
            let size = width + mask.count_ones() as usize;
            if mask == 0 || mask >> len != 0 || size >= len {
                return Err(ProtocolError::Malformed("invalid uplink mask").into());
            }
            let Some(changes) = body.get(width..size) else {
                return Ok(None);
            };
            for &value in changes {
                prev[mask.trailing_zeros() as usize] = value;
                mask &= mask - 1;
            }
            size
        } else {
            0
        };
        out.extend_from_slice(prev);
        Ok(Some(header + size))
    }
}
