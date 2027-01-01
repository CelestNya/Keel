//! A sans-IO Keel session.
//!
//! The session turns the byte stream produced by Minecraft's pipeline into Keel
//! frames and back, performing the handshake on the way. It never touches a socket:
//! callers feed it bytes and collect what it produces. This keeps the protocol logic
//! identical for every transport and makes it trivially testable.
//!
//! Two APIs are offered:
//!
//! * [`Session`] — a single-threaded duplex object, convenient behind JNI where a
//!   Netty event loop serialises all calls.
//! * [`client_handshake`] / [`ServerHandshake`] — produce independent [`Encoder`] and
//!   [`Decoder`] halves for transports that read and write concurrently.

mod adaptive;
mod buffer;
mod compact;
mod decoder;
mod duplex;
mod encoder;
mod handshake;

pub use buffer::OutputBuffer;
pub use decoder::Decoder;
pub use duplex::Session;
pub use encoder::Encoder;
pub use handshake::{Accepted, ServerHandshake, client_handshake};

use crate::codec::{CodecError, CodecParams};
use crate::protocol::{HelloStatus, ProtocolError};

/// Largest uncompressed batch carried by one frame (4 MiB).
///
/// Encoders split larger writes, decoders refuse batches that inflate beyond it.
pub const MAX_BATCH_LEN: usize = 4 << 20;

/// Both peers support a second, ordered zstd stream for server terrain writes.
pub const CAPABILITY_ADAPTIVE_COMPRESSION: u32 = 0x10;

/// Compact serverbound batches after both peers have accepted the hello.
pub const CAPABILITY_COMPACT_UPLINK: u32 = 0x1000;

/// Compact clientbound batches immediately after the accepted server hello.
pub const CAPABILITY_COMPACT_DOWNLINK: u32 = 0x20000;

/// Which side of the connection a session represents.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Role {
    /// The side that opened the connection and sends the [`ClientHello`].
    ///
    /// [`ClientHello`]: crate::protocol::ClientHello
    Client,
    /// The side that accepted the connection.
    Server,
}

/// Local settings of a session.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SessionConfig {
    /// Optional application features supported by the caller.
    pub capabilities: u32,
    /// Codec used for frames this side sends.
    pub codec: CodecParams,
    /// Largest zstd window (as a base-2 logarithm) the peer may ask us to allocate.
    pub max_peer_window_log: u8,
}

impl Default for SessionConfig {
    fn default() -> Self {
        Self {
            capabilities: 0,
            codec: CodecParams::Zstd {
                level: 3,
                window_log: 22,
            },
            max_peer_window_log: 24,
        }
    }
}

/// Byte counters of a session.
///
/// `app` counts Minecraft bytes before encoding, `wire` counts Keel bytes as they
/// travel over the transport, so `wire / app` is the effective compression ratio.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SessionStats {
    /// Minecraft bytes handed to the encoder.
    pub app_bytes_out: u64,
    /// Bytes emitted by the encoder, including frame headers and the handshake.
    pub wire_bytes_out: u64,
    /// Minecraft bytes produced by the decoder.
    pub app_bytes_in: u64,
    /// Bytes fed into the decoder, including frame headers and the handshake.
    pub wire_bytes_in: u64,
}

impl std::ops::Add for SessionStats {
    type Output = Self;

    fn add(self, rhs: Self) -> Self {
        Self {
            app_bytes_out: self.app_bytes_out + rhs.app_bytes_out,
            wire_bytes_out: self.wire_bytes_out + rhs.wire_bytes_out,
            app_bytes_in: self.app_bytes_in + rhs.app_bytes_in,
            wire_bytes_in: self.wire_bytes_in + rhs.wire_bytes_in,
        }
    }
}

/// Errors that terminate a session.
#[derive(Debug, thiserror::Error)]
pub enum SessionError {
    /// The peer violated the wire format.
    #[error(transparent)]
    Protocol(#[from] ProtocolError),
    /// Compression or decompression failed.
    #[error(transparent)]
    Codec(#[from] CodecError),
    /// The server declined the handshake.
    ///
    /// On the server side, `reply` holds the encoded [`ServerHello`] that must still be
    /// delivered to the client before closing; on the client side it is empty.
    ///
    /// [`ServerHello`]: crate::protocol::ServerHello
    #[error("handshake rejected: {status}")]
    Rejected {
        /// Reason reported by the server.
        status: HelloStatus,
        /// Bytes to send to the peer before closing, if any.
        reply: Vec<u8>,
    },
    /// The server answered with a protocol revision we do not speak.
    #[error("server speaks unsupported protocol version {0}")]
    UnsupportedVersion(u16),
    /// Data was written before the handshake allowed it.
    #[error("session is not established yet")]
    NotEstablished,
    /// The session already failed and cannot be used any more.
    #[error("session has already failed")]
    Failed,
}

#[cfg(test)]
mod tests;
