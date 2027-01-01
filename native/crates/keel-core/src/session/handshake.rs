//! Session establishment for both roles.

use super::{
    CAPABILITY_ADAPTIVE_COMPRESSION, Decoder, Encoder, SessionConfig, SessionError, adaptive,
};
use crate::codec::{CodecError, Compressor, Decompressor};
use crate::protocol::{ClientHello, HelloStatus, PROTOCOL_VERSION, ServerHello};

/// Starts a client session.
///
/// Returns the encoded [`ClientHello`] together with both halves. The encoder is usable
/// immediately: Keel is optimistic, so the client never waits a round trip for the
/// [`ServerHello`] before sending Minecraft data. The decoder expects the server's hello
/// as the first incoming bytes.
///
/// # Errors
///
/// Fails if the local codec parameters are invalid.
pub fn client_handshake(
    config: SessionConfig,
) -> Result<(Vec<u8>, Encoder, Decoder), SessionError> {
    let compressor = Compressor::new(config.codec)?;
    let mut hello = Vec::new();
    let mut offer = ClientHello::new(config.codec);
    offer.capabilities = config.capabilities;
    offer.encode(&mut hello);
    let encoder = Encoder::new(compressor, hello.len(), None);
    Ok((
        hello,
        encoder,
        Decoder::awaiting_server_hello(config.max_peer_window_log, config.capabilities),
    ))
}

/// Server-side handshake: buffers bytes until a complete [`ClientHello`] arrived.
#[derive(Debug)]
pub struct ServerHandshake {
    config: SessionConfig,
    buffer: Vec<u8>,
}

/// A successfully established server session.
#[derive(Debug)]
pub struct Accepted {
    /// The encoded [`ServerHello`] that must be sent before any frame.
    pub reply: Vec<u8>,
    /// The sending half.
    pub encoder: Encoder,
    /// The receiving half.
    pub decoder: Decoder,
    /// Bytes that followed the hello and must be fed to `decoder`.
    pub leftover: Vec<u8>,
}

impl ServerHandshake {
    /// Creates a handshake that answers with `config`.
    #[must_use]
    pub fn new(config: SessionConfig) -> Self {
        Self {
            config,
            buffer: Vec::new(),
        }
    }

    /// Feeds bytes received from the client.
    ///
    /// Returns `Ok(None)` while the hello is incomplete.
    ///
    /// # Errors
    ///
    /// * [`SessionError::Protocol`] if the client does not speak Keel.
    /// * [`SessionError::Rejected`] if the client's version or codec is unacceptable; the
    ///   error carries the rejecting [`ServerHello`] that should be sent before closing.
    /// * [`SessionError::Codec`] if the local configuration is invalid.
    pub fn feed(&mut self, input: &[u8]) -> Result<Option<Accepted>, SessionError> {
        self.buffer.extend_from_slice(input);
        let Some((hello, len)) = ClientHello::decode(&self.buffer)? else {
            return Ok(None);
        };
        let handshake_in = len;

        let reject = |status| {
            let mut reply = Vec::new();
            ServerHello::with_status(status, self.config.codec).encode(&mut reply);
            SessionError::Rejected { status, reply }
        };
        if hello.version != PROTOCOL_VERSION {
            return Err(reject(HelloStatus::UnsupportedVersion));
        }
        let decompressor = match Decompressor::new(hello.codec, self.config.max_peer_window_log) {
            Ok(decompressor) => decompressor,
            Err(CodecError::InvalidParams(_)) => return Err(reject(HelloStatus::CodecRejected)),
            Err(other) => return Err(other.into()),
        };
        let compressor = Compressor::new(self.config.codec)?;

        let mut reply = Vec::new();
        let mut answer = ServerHello::accepted(self.config.codec);
        answer.capabilities = hello.capabilities & self.config.capabilities;
        let high = if answer.capabilities & CAPABILITY_ADAPTIVE_COMPRESSION != 0 {
            adaptive::high_codec(self.config.codec)
        } else {
            None
        };
        if high.is_none() {
            answer.capabilities &= !CAPABILITY_ADAPTIVE_COMPRESSION;
        }
        answer.encode(&mut reply);
        let mut leftover = std::mem::take(&mut self.buffer);
        leftover.drain(..len);
        let mut encoder = Encoder::new(compressor, reply.len(), high);
        if answer.capabilities & super::CAPABILITY_COMPACT_DOWNLINK != 0 {
            encoder.enable_downlink();
        }
        Ok(Some(Accepted {
            encoder,
            decoder: Decoder::established(
                decompressor,
                self.config.max_peer_window_log,
                handshake_in,
                answer.capabilities,
            ),
            reply,
            leftover,
        }))
    }
}
