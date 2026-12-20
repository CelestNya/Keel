//! The receiving half of a session.

use super::{MAX_BATCH_LEN, SessionError, SessionStats};
use crate::codec::Decompressor;
use crate::protocol::frame::{self, DEFAULT_MAX_FRAME_LEN, FrameKind};
use crate::protocol::{HelloStatus, PROTOCOL_VERSION, ServerHello};

/// Decodes Keel frames back into Minecraft bytes.
#[derive(Debug)]
pub struct Decoder {
    state: State,
    max_peer_window_log: u8,
    pending: Vec<u8>,
    stats: SessionStats,
}

#[derive(Debug)]
enum State {
    /// Client side: the first bytes from the server must be its [`ServerHello`].
    AwaitingServerHello,
    Established(Decompressor),
    Failed,
}

impl Decoder {
    pub(super) fn awaiting_server_hello(max_peer_window_log: u8) -> Self {
        Self::with_state(State::AwaitingServerHello, max_peer_window_log, 0)
    }

    pub(super) fn established(
        decompressor: Decompressor,
        max_peer_window_log: u8,
        handshake_bytes: usize,
    ) -> Self {
        Self::with_state(
            State::Established(decompressor),
            max_peer_window_log,
            handshake_bytes,
        )
    }

    fn with_state(state: State, max_peer_window_log: u8, handshake_bytes: usize) -> Self {
        let stats = SessionStats {
            wire_bytes_in: handshake_bytes as u64,
            ..SessionStats::default()
        };
        Self {
            state,
            max_peer_window_log,
            pending: Vec::new(),
            stats,
        }
    }

    /// Feeds transport bytes and appends every Minecraft byte they complete to `out`.
    ///
    /// Partial frames are buffered internally until the rest arrives.
    ///
    /// # Errors
    ///
    /// Fails on protocol violations, corrupt compressed data or a rejected handshake.
    /// The decoder is unusable afterwards.
    pub fn decode(&mut self, input: &[u8], out: &mut Vec<u8>) -> Result<(), SessionError> {
        self.stats.wire_bytes_in += input.len() as u64;
        let start = out.len();
        let result = if self.pending.is_empty() {
            // Fast path: parse straight from the caller's buffer, keep only the tail.
            self.process(input, out)
                .map(|consumed| self.pending.extend_from_slice(&input[consumed..]))
        } else {
            self.pending.extend_from_slice(input);
            let pending = std::mem::take(&mut self.pending);
            self.process(&pending, out).map(|consumed| {
                self.pending = pending;
                self.pending.drain(..consumed);
            })
        };
        self.stats.app_bytes_in += (out.len() - start) as u64;
        if result.is_err() {
            self.state = State::Failed;
            self.pending = Vec::new();
        }
        result
    }

    pub(super) fn ready(&self) -> bool {
        matches!(self.state, State::Established(_))
    }

    /// Byte counters of this half.
    #[must_use]
    pub fn stats(&self) -> SessionStats {
        self.stats
    }

    /// Processes as much of `src` as possible and returns the number of bytes consumed.
    fn process(&mut self, src: &[u8], out: &mut Vec<u8>) -> Result<usize, SessionError> {
        let mut consumed = 0;
        loop {
            let rest = &src[consumed..];
            match &mut self.state {
                State::Failed => return Err(SessionError::Failed),
                State::AwaitingServerHello => {
                    let Some((hello, len)) = ServerHello::decode(rest)? else {
                        return Ok(consumed);
                    };
                    self.state = State::Established(self.accept_server_hello(&hello)?);
                    consumed += len;
                }
                State::Established(decompressor) => {
                    let Some(frame) = frame::decode(rest, DEFAULT_MAX_FRAME_LEN)? else {
                        return Ok(consumed);
                    };
                    // Both frame types share the same buffered output budget.
                    let remaining = (16usize << 20).saturating_sub(out.len());
                    match frame.kind {
                        FrameKind::Raw => {
                            if frame.body.len() > remaining {
                                return Err(crate::codec::CodecError::OutputLimit {
                                    limit: remaining,
                                }
                                .into());
                            }
                            out.extend_from_slice(&rest[frame.body]);
                        }
                        FrameKind::Data => {
                            decompressor.decompress(
                                &rest[frame.body],
                                out,
                                MAX_BATCH_LEN.min(remaining),
                            )?;
                        }
                    }
                    consumed += frame.consumed;
                }
            }
        }
    }

    fn accept_server_hello(&self, hello: &ServerHello) -> Result<Decompressor, SessionError> {
        if hello.status != HelloStatus::Accepted {
            return Err(SessionError::Rejected {
                status: hello.status,
                reply: Vec::new(),
            });
        }
        if hello.version != PROTOCOL_VERSION {
            return Err(SessionError::UnsupportedVersion(hello.version));
        }
        Ok(Decompressor::new(hello.codec, self.max_peer_window_log)?)
    }
}
