//! Compact batch headers and four independent histories per direction.
//! Downlink slots 2 and 3 predict codec output, preserving both zstd streams.

use super::{SessionError, decoder::decode_data};
use crate::codec::{CodecError, Decompressor};
use crate::protocol::{
    ProtocolError,
    frame::{DEFAULT_MAX_FRAME_LEN, RAW_LIMIT},
    varint,
};

const MAX_SHORT: usize = 48;
// Codes 0..=7 are reserved for repeats and patches. DATA codes follow
// the direction's last raw literal (7 + 16 on download, 7 + 48 on upload).
const RAW_OFFSET: u8 = 7;
const DOWNLINK_OFFSET: u8 = 23;
const UPLINK_OFFSET: u8 = 55;

#[derive(Debug)]
pub(super) struct History {
    pub(super) started: bool,
    downlink: bool,
    lengths: [u8; 4],
    bytes: [u8; 100],
}

impl Default for History {
    fn default() -> Self {
        Self {
            started: false,
            downlink: false,
            lengths: [0; 4],
            bytes: [0; 100],
        }
    }
}

// Slot capacities are 4, 16, 32 and 48 bytes. Downlink DATA uses only
// the last two slots and can never displace a RAW batch.
const OFFSETS: [usize; 4] = [0, 4, 20, 52];

fn slot(len: usize) -> usize {
    match len {
        1..=4 => 0,
        5..=16 => 1,
        17..=32 => 2,
        _ => 3,
    }
}

fn data_slot(len: usize) -> usize {
    if len <= 16 { 2 } else { 3 }
}

impl History {
    pub(super) fn downlink() -> Self {
        Self {
            started: true,
            downlink: true,
            ..Self::default()
        }
    }

    fn data_offset(&self) -> u32 {
        u32::from(if self.downlink {
            DOWNLINK_OFFSET
        } else {
            UPLINK_OFFSET
        })
    }

    pub(super) fn try_raw(&mut self, batch: &[u8], out: &mut Vec<u8>) -> bool {
        if !self.started {
            out.push(0);
            self.started = true;
        }
        // Preserve the ordinary RAW boundary for downlink zstd history.
        let limit = if self.downlink { RAW_LIMIT } else { MAX_SHORT };
        if batch.len() > limit {
            return false;
        }
        self.encode_short(batch, slot(batch.len()), RAW_OFFSET, out);
        true
    }

    pub(super) fn encode_data(&mut self, data: &[u8], out: &mut Vec<u8>) {
        if self.downlink && data.len() <= MAX_SHORT {
            self.encode_short(data, data_slot(data.len()), DOWNLINK_OFFSET, out);
        } else {
            let size = u32::try_from(data.len()).expect("bounded batch");
            varint::put(out, size + self.data_offset());
            out.extend_from_slice(data);
        }
    }

    fn encode_short(&mut self, batch: &[u8], index: usize, offset: u8, out: &mut Vec<u8>) {
        let len = batch.len();
        let start = OFFSETS[index];
        let prev = &mut self.bytes[start..start + len];
        let mut mask = 0u64;
        if usize::from(self.lengths[index]) == len {
            if prev == batch {
                out.push(u8::try_from(index).expect("four slots"));
                return;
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
            out.push(offset + self.lengths[index]);
            out.extend_from_slice(batch);
        }
        prev.copy_from_slice(batch);
    }

    // Commit a change only when the entire body has arrived.
    pub(super) fn decode(
        &mut self,
        src: &[u8],
        codec: &mut Decompressor,
        high: Option<&mut Decompressor>,
        out: &mut Vec<u8>,
        remaining: usize,
    ) -> Result<Option<usize>, SessionError> {
        let Some((code, header)) = varint::decode(src)? else {
            return Ok(None);
        };
        let body = &src[header..];
        let (index, len) = if code > self.data_offset() {
            let size = (code - self.data_offset()) as usize;
            if size > DEFAULT_MAX_FRAME_LEN {
                return Err(ProtocolError::FrameTooLarge {
                    size,
                    limit: DEFAULT_MAX_FRAME_LEN,
                }
                .into());
            }
            if !self.downlink || size > MAX_SHORT {
                let Some(data) = body.get(..size) else {
                    return Ok(None);
                };
                decode_data(codec, high, data, out, remaining)?;
                return Ok(Some(header + size));
            }
            (data_slot(size), size)
        } else if code < 8 {
            let index = (code & 3) as usize;
            (index, usize::from(self.lengths[index]))
        } else {
            let len = (code - u32::from(RAW_OFFSET)) as usize;
            (slot(len), len)
        };
        if len == 0 {
            return Err(ProtocolError::Malformed("missing compact history").into());
        }
        let encoded = self.downlink && index >= 2;
        if !encoded && len > remaining {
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
                return Err(ProtocolError::Malformed("invalid compact mask").into());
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
        if encoded {
            decode_data(codec, high, prev, out, remaining)?;
        } else {
            out.extend_from_slice(prev);
        }
        Ok(Some(header + size))
    }
}
