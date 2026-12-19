//! Handshake messages exchanged at the start of every NetTest session.
//!
//! ```text
//! ClientHello := MAGIC[4] | version:u16 | capabilities:u32 | codec[3] | ext_len:u16 | ext
//! ServerHello := status:u8 | version:u16 | capabilities:u32 | codec[3] | ext_len:u16 | ext
//! codec       := algorithm:u8 | level:i8 | window_log:u8
//! ```
//!
//! All integers are big-endian. `codec` describes how the *sender* compresses the
//! frames it emits, so each direction is negotiated independently. Extensions are
//! opaque for now and are reserved for future protocol revisions.

use bytes::{Buf, BufMut};

use super::ProtocolError;
use crate::codec::CodecParams;

/// The first four bytes of every NetTest session.
///
/// The leading zero byte can never start a valid vanilla handshake (it would be an
/// empty packet) and differs from the legacy `0xFE` server-list ping, which lets a
/// server distinguish NetTest clients from vanilla ones by peeking a single byte.
pub const MAGIC: [u8; 4] = *b"\0NTP";

/// The protocol revision implemented by this crate.
pub const PROTOCOL_VERSION: u16 = 1;

const CODEC_LEN: usize = 3;
const CLIENT_FIXED_LEN: usize = MAGIC.len() + 2 + 4 + CODEC_LEN + 2;
const SERVER_FIXED_LEN: usize = 1 + 2 + 4 + CODEC_LEN + 2;

/// The opening message of a session, sent by the client.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClientHello {
    /// Protocol revision spoken by the client.
    pub version: u16,
    /// Capability bits advertised by the client. No bits are defined yet.
    pub capabilities: u32,
    /// Codec the client uses for client-to-server frames.
    pub codec: CodecParams,
    /// Opaque extension bytes, reserved for future revisions.
    pub extensions: Vec<u8>,
}

/// The server's answer to a [`ClientHello`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerHello {
    /// Whether the server accepted the session.
    pub status: HelloStatus,
    /// Protocol revision spoken by the server.
    pub version: u16,
    /// Capability bits accepted by the server.
    pub capabilities: u32,
    /// Codec the server uses for server-to-client frames.
    pub codec: CodecParams,
    /// Opaque extension bytes, reserved for future revisions.
    pub extensions: Vec<u8>,
}

/// Outcome of the handshake as reported by the server.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum HelloStatus {
    /// The session is established.
    Accepted = 0,
    /// The server does not speak the client's protocol revision.
    UnsupportedVersion = 1,
    /// The client's codec parameters exceed the server's limits.
    CodecRejected = 2,
}

impl TryFrom<u8> for HelloStatus {
    type Error = ProtocolError;

    fn try_from(value: u8) -> Result<Self, Self::Error> {
        match value {
            0 => Ok(Self::Accepted),
            1 => Ok(Self::UnsupportedVersion),
            2 => Ok(Self::CodecRejected),
            other => Err(ProtocolError::UnknownStatus(other)),
        }
    }
}

impl std::fmt::Display for HelloStatus {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::Accepted => "accepted",
            Self::UnsupportedVersion => "unsupported protocol version",
            Self::CodecRejected => "codec parameters rejected",
        })
    }
}

impl ClientHello {
    /// Creates a hello for the current [`PROTOCOL_VERSION`].
    #[must_use]
    pub fn new(codec: CodecParams) -> Self {
        Self {
            version: PROTOCOL_VERSION,
            capabilities: 0,
            codec,
            extensions: Vec::new(),
        }
    }

    /// Appends the encoded message to `buf`.
    pub fn encode(&self, buf: &mut impl BufMut) {
        buf.put_slice(&MAGIC);
        buf.put_u16(self.version);
        buf.put_u32(self.capabilities);
        put_codec(buf, self.codec);
        put_extensions(buf, &self.extensions);
    }

    /// Decodes a hello from the start of `src`.
    ///
    /// Returns `Ok(None)` if more bytes are required, otherwise the message and the
    /// number of bytes consumed.
    ///
    /// # Errors
    ///
    /// Fails if the magic does not match or the codec description is invalid.
    pub fn decode(src: &[u8]) -> Result<Option<(Self, usize)>, ProtocolError> {
        let magic_len = src.len().min(MAGIC.len());
        if src[..magic_len] != MAGIC[..magic_len] {
            return Err(ProtocolError::BadMagic);
        }
        let Some(total) = total_len(src, CLIENT_FIXED_LEN) else {
            return Ok(None);
        };
        let mut cur = &src[MAGIC.len()..total];
        let version = cur.get_u16();
        let capabilities = cur.get_u32();
        let codec = get_codec(&mut cur)?;
        cur.advance(2);
        Ok(Some((
            Self {
                version,
                capabilities,
                codec,
                extensions: cur.to_vec(),
            },
            total,
        )))
    }
}

impl ServerHello {
    /// Creates an accepting hello for the current [`PROTOCOL_VERSION`].
    #[must_use]
    pub fn accepted(codec: CodecParams) -> Self {
        Self::with_status(HelloStatus::Accepted, codec)
    }

    /// Creates a hello carrying `status` for the current [`PROTOCOL_VERSION`].
    #[must_use]
    pub fn with_status(status: HelloStatus, codec: CodecParams) -> Self {
        Self {
            status,
            version: PROTOCOL_VERSION,
            capabilities: 0,
            codec,
            extensions: Vec::new(),
        }
    }

    /// Appends the encoded message to `buf`.
    pub fn encode(&self, buf: &mut impl BufMut) {
        buf.put_u8(self.status as u8);
        buf.put_u16(self.version);
        buf.put_u32(self.capabilities);
        put_codec(buf, self.codec);
        put_extensions(buf, &self.extensions);
    }

    /// Decodes a hello from the start of `src`.
    ///
    /// Returns `Ok(None)` if more bytes are required, otherwise the message and the
    /// number of bytes consumed.
    ///
    /// # Errors
    ///
    /// Fails if the status or codec description is invalid.
    pub fn decode(src: &[u8]) -> Result<Option<(Self, usize)>, ProtocolError> {
        let Some(total) = total_len(src, SERVER_FIXED_LEN) else {
            return Ok(None);
        };
        let mut cur = &src[..total];
        let status = HelloStatus::try_from(cur.get_u8())?;
        let version = cur.get_u16();
        let capabilities = cur.get_u32();
        let codec = get_codec(&mut cur)?;
        cur.advance(2);
        Ok(Some((
            Self {
                status,
                version,
                capabilities,
                codec,
                extensions: cur.to_vec(),
            },
            total,
        )))
    }
}

/// Returns the full message length once the fixed part (which ends with `ext_len`)
/// and all extension bytes are available.
fn total_len(src: &[u8], fixed_len: usize) -> Option<usize> {
    let ext_len = src.get(fixed_len - 2..fixed_len)?;
    let total = fixed_len + usize::from(u16::from_be_bytes([ext_len[0], ext_len[1]]));
    (src.len() >= total).then_some(total)
}

fn put_codec(buf: &mut impl BufMut, codec: CodecParams) {
    let (algorithm, level, window_log) = codec.to_wire();
    buf.put_u8(algorithm);
    buf.put_i8(level);
    buf.put_u8(window_log);
}

fn get_codec(cur: &mut &[u8]) -> Result<CodecParams, ProtocolError> {
    let algorithm = cur.get_u8();
    let level = cur.get_i8();
    let window_log = cur.get_u8();
    CodecParams::from_wire(algorithm, level, window_log)
}

fn put_extensions(buf: &mut impl BufMut, extensions: &[u8]) {
    let len = u16::try_from(extensions.len()).expect("hello extensions exceed 64 KiB");
    buf.put_u16(len);
    buf.put_slice(extensions);
}

#[cfg(test)]
mod tests {
    use super::*;

    const ZSTD: CodecParams = CodecParams::Zstd {
        level: 3,
        window_log: 22,
    };

    #[test]
    fn client_hello_round_trips() {
        let hello = ClientHello {
            extensions: vec![1, 2, 3],
            ..ClientHello::new(ZSTD)
        };
        let mut buf = Vec::new();
        hello.encode(&mut buf);
        assert_eq!(&buf[..4], &MAGIC);
        assert_eq!(ClientHello::decode(&buf), Ok(Some((hello, buf.len()))));
    }

    #[test]
    fn server_hello_round_trips() {
        let hello = ServerHello::with_status(HelloStatus::CodecRejected, CodecParams::Identity);
        let mut buf = Vec::new();
        hello.encode(&mut buf);
        assert_eq!(ServerHello::decode(&buf), Ok(Some((hello, buf.len()))));
    }

    #[test]
    fn waits_for_every_byte() {
        let mut buf = Vec::new();
        ClientHello::new(ZSTD).encode(&mut buf);
        for end in 0..buf.len() {
            assert_eq!(
                ClientHello::decode(&buf[..end]),
                Ok(None),
                "prefix of {end} bytes"
            );
        }
    }

    #[test]
    fn rejects_vanilla_handshake_on_first_byte() {
        // A vanilla handshake starts with its VarInt length, never with zero.
        assert_eq!(ClientHello::decode(&[0x10]), Err(ProtocolError::BadMagic));
        assert_eq!(
            ClientHello::decode(&[0xFE, 0x01]),
            Err(ProtocolError::BadMagic)
        );
    }
}
