//! The NetTest wire format.
//!
//! A NetTest session starts with a [`ClientHello`] sent by the client, answered by a
//! [`ServerHello`]. Afterwards both directions carry a sequence of length-prefixed
//! [frames](frame). See `docs/protocol.md` for the normative description.

pub mod frame;
pub mod hello;
pub mod varint;

pub use hello::{ClientHello, HelloStatus, MAGIC, PROTOCOL_VERSION, ServerHello};

/// Errors raised while parsing or validating NetTest wire data.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum ProtocolError {
    /// A VarInt used more than five bytes or overflowed 32 bits.
    #[error("VarInt is longer than 5 bytes")]
    VarIntTooLong,
    /// The stream does not start with the NetTest magic.
    #[error("peer does not speak the NetTest protocol (bad magic)")]
    BadMagic,
    /// A frame announced a length above the negotiated limit.
    #[error("frame of {size} bytes exceeds the limit of {limit} bytes")]
    FrameTooLarge {
        /// Announced frame size.
        size: usize,
        /// Maximum accepted frame size.
        limit: usize,
    },
    /// A frame used a kind byte this implementation does not understand.
    #[error("unknown frame kind {0:#04x}")]
    UnknownFrameKind(u8),
    /// A handshake message referenced an unknown codec algorithm.
    #[error("unknown codec algorithm {0}")]
    UnknownCodec(u8),
    /// A handshake message referenced an unknown status code.
    #[error("unknown handshake status {0}")]
    UnknownStatus(u8),
    /// A frame was syntactically invalid.
    #[error("malformed frame: {0}")]
    Malformed(&'static str),
}
