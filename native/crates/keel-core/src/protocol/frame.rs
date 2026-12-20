//! Length-prefixed frames carried after the handshake.
//!
//! ```text
//! Frame := length:VarInt | kind:u8 | body[length - 1]
//! ```
//!
//! `length` covers the kind byte and the body. Unknown kinds are a protocol error so
//! that a peer can never silently drop data it does not understand.

use bytes::BufMut;

use super::{ProtocolError, varint};

/// Default upper bound for a single frame (8 MiB), comfortably above the largest
/// vanilla packet after compression.
pub const DEFAULT_MAX_FRAME_LEN: usize = 8 << 20;

/// Tiny batches bypass the stream codec without changing its history.
pub const RAW_LIMIT: usize = 16;

/// The type of a frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameKind {
    /// A batch of Minecraft packets, encoded with the sender's codec.
    Data = 0x01,
    /// A short uncompressed batch.
    Raw = 0x02,
}

impl TryFrom<u8> for FrameKind {
    type Error = ProtocolError;

    fn try_from(value: u8) -> Result<Self, Self::Error> {
        match value {
            0x01 => Ok(Self::Data),
            0x02 => Ok(Self::Raw),
            other => Err(ProtocolError::UnknownFrameKind(other)),
        }
    }
}

/// A frame located inside a byte buffer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FrameRef {
    /// Kind of the frame.
    pub kind: FrameKind,
    /// Range of the body within the decoded buffer.
    pub body: std::ops::Range<usize>,
    /// Total number of bytes the frame occupied, including its header.
    pub consumed: usize,
}

/// Appends a frame header announcing a body of `body_len` bytes.
///
/// # Panics
///
/// Panics if the resulting frame length does not fit into a VarInt.
pub fn put_header(buf: &mut impl BufMut, kind: FrameKind, body_len: usize) {
    let len = u32::try_from(body_len + 1).expect("frame body exceeds u32::MAX");
    varint::put(buf, len);
    buf.put_u8(kind as u8);
}

/// Locates the first complete frame in `src`.
///
/// Returns `Ok(None)` if `src` does not contain a complete frame yet.
///
/// # Errors
///
/// Fails on malformed headers, unknown kinds, or frames longer than `max_len`.
pub fn decode(src: &[u8], max_len: usize) -> Result<Option<FrameRef>, ProtocolError> {
    let Some((len, header_len)) = varint::decode(src)? else {
        return Ok(None);
    };
    let len = len as usize;
    if len == 0 {
        return Err(ProtocolError::Malformed("zero-length frame"));
    }
    if len > max_len {
        return Err(ProtocolError::FrameTooLarge {
            size: len,
            limit: max_len,
        });
    }
    if src.len() > header_len
        && src[header_len] == FrameKind::Raw as u8
        && !(2..=RAW_LIMIT + 1).contains(&len)
    {
        return Err(ProtocolError::Malformed("invalid raw batch size"));
    }
    let consumed = header_len + len;
    if src.len() < consumed {
        return Ok(None);
    }
    let kind = FrameKind::try_from(src[header_len])?;
    Ok(Some(FrameRef {
        kind,
        body: header_len + 1..consumed,
        consumed,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(body: &[u8]) -> Vec<u8> {
        let mut buf = Vec::new();
        put_header(&mut buf, FrameKind::Data, body.len());
        buf.extend_from_slice(body);
        buf
    }

    #[test]
    fn decodes_complete_frame() {
        let buf = frame(b"hello");
        let decoded = decode(&buf, DEFAULT_MAX_FRAME_LEN).unwrap().unwrap();
        assert_eq!(decoded.kind, FrameKind::Data);
        assert_eq!(&buf[decoded.body], b"hello");
        assert_eq!(decoded.consumed, buf.len());
    }

    #[test]
    fn waits_for_partial_frame() {
        let buf = frame(b"hello");
        for end in 0..buf.len() {
            assert_eq!(decode(&buf[..end], DEFAULT_MAX_FRAME_LEN), Ok(None));
        }
    }

    #[test]
    fn enforces_limits_before_buffering() {
        let mut header = Vec::new();
        put_header(&mut header, FrameKind::Data, 1024);
        assert_eq!(
            decode(&header, 16),
            Err(ProtocolError::FrameTooLarge {
                size: 1025,
                limit: 16
            })
        );
    }

    #[test]
    fn rejects_unknown_kinds_and_empty_frames() {
        assert_eq!(
            decode(&[0x01, 0x7F], 16),
            Err(ProtocolError::UnknownFrameKind(0x7F))
        );
        assert_eq!(
            decode(&[0x00], 16),
            Err(ProtocolError::Malformed("zero-length frame"))
        );
    }
}
