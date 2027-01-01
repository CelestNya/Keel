//! The receiving half of a session.

use super::{CAPABILITY_ADAPTIVE_COMPRESSION, MAX_BATCH_LEN, SessionError, SessionStats, adaptive};
use crate::codec::Decompressor;
use crate::protocol::frame::{self, DEFAULT_MAX_FRAME_LEN, FrameKind};
use crate::protocol::{HelloStatus, PROTOCOL_VERSION, ProtocolError, ServerHello};

const MAX_OUTPUT: usize = 16 << 20;

enum Progress {
    NeedInput(usize),
    Drain(usize),
}

/// Decodes Keel frames back into Minecraft bytes.
#[derive(Debug)]
pub struct Decoder {
    state: State,
    high: Option<Decompressor>,
    compact: Option<Box<super::compact::History>>,
    max_peer_window_log: u8,
    capabilities: u32,
    pending: Vec<u8>,
    wire_bytes: u64,
    app_bytes: u64,
}

#[derive(Debug)]
enum State {
    /// Client side: the first bytes from the server must be its [`ServerHello`].
    AwaitingServerHello,
    Established(Decompressor),
    Failed,
}

impl Decoder {
    pub(super) fn awaiting_server_hello(max_peer_window_log: u8, offered: u32) -> Self {
        Self::with_state(State::AwaitingServerHello, max_peer_window_log, 0, offered)
    }

    pub(super) fn established(
        decompressor: Decompressor,
        max_peer_window_log: u8,
        handshake_bytes: usize,
        capabilities: u32,
    ) -> Self {
        Self::with_state(
            State::Established(decompressor),
            max_peer_window_log,
            handshake_bytes,
            capabilities,
        )
    }

    fn with_state(
        state: State,
        max_peer_window_log: u8,
        handshake_bytes: usize,
        capabilities: u32,
    ) -> Self {
        let compact = (matches!(state, State::Established(_))
            && capabilities & super::CAPABILITY_COMPACT_UPLINK != 0)
            .then(Box::default);
        Self {
            state,
            compact,
            high: None,
            max_peer_window_log,
            capabilities,
            pending: Vec::new(),
            wire_bytes: handshake_bytes as u64,
            app_bytes: 0,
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
        self.feed(input, out, false).map(|_| ())
    }

    /// In streaming mode leave complete, unprocessed input with the caller. Only
    /// a split header or body needs to survive the lifetime of the input slice.
    pub(super) fn feed(
        &mut self,
        input: &[u8],
        out: &mut Vec<u8>,
        streaming: bool,
    ) -> Result<usize, SessionError> {
        let start = out.len();
        let mut pending = std::mem::take(&mut self.pending);
        let previous = pending.len();
        let src = if previous == 0 {
            input
        } else {
            pending.extend_from_slice(input);
            &pending[..]
        };
        let result = self.process(src, out, streaming);
        self.app_bytes += (out.len() - start) as u64;
        let consumed = match result {
            Ok(Progress::NeedInput(n)) => {
                if previous == 0 {
                    pending.extend_from_slice(&input[n..]);
                } else {
                    pending.drain(..n);
                }
                self.pending = pending;
                input.len()
            }
            Ok(Progress::Drain(n)) => n - previous,
            Err(error) => {
                self.wire_bytes += input.len() as u64;
                self.state = State::Failed;
                return Err(error);
            }
        };
        self.wire_bytes += consumed as u64;
        Ok(consumed)
    }

    pub(super) fn ready(&self) -> bool {
        matches!(self.state, State::Established(_))
    }

    /// Application features agreed by both peers. Zero until the reply is validated.
    #[must_use]
    pub fn capabilities(&self) -> u32 {
        if self.ready() { self.capabilities } else { 0 }
    }

    /// Byte counters of this half.
    #[must_use]
    pub fn stats(&self) -> SessionStats {
        SessionStats {
            wire_bytes_in: self.wire_bytes,
            app_bytes_in: self.app_bytes,
            ..SessionStats::default()
        }
    }

    /// Processes as much of `src` as possible and returns the number of bytes consumed.
    fn process(
        &mut self,
        src: &[u8],
        out: &mut Vec<u8>,
        streaming: bool,
    ) -> Result<Progress, SessionError> {
        let mut consumed = 0;
        loop {
            let rest = &src[consumed..];
            match &mut self.state {
                State::Failed => return Err(SessionError::Failed),
                State::AwaitingServerHello => {
                    let Some((hello, len)) = ServerHello::decode(rest)? else {
                        return Ok(Progress::NeedInput(consumed));
                    };
                    self.state = State::Established(self.accept_server_hello(&hello)?);
                    self.capabilities &= hello.capabilities;
                    if self.capabilities & super::CAPABILITY_COMPACT_DOWNLINK != 0 {
                        self.compact = Some(Box::new(super::compact::History::downlink()));
                    }
                    if self.capabilities & CAPABILITY_ADAPTIVE_COMPRESSION != 0 {
                        let codec =
                            adaptive::high_codec(hello.codec).ok_or(ProtocolError::Malformed(
                                "adaptive compression requires server zstd level 3",
                            ))?;
                        self.high = Some(Decompressor::new(codec, self.max_peer_window_log)?);
                    }
                    consumed += len;
                }
                State::Established(decompressor) => {
                    let remaining = MAX_OUTPUT.saturating_sub(out.len());
                    // A decoder cannot rewind zstd or compact history. Reserve room
                    // for a worst-case batch before touching the next record.
                    if streaming && remaining < MAX_BATCH_LEN && !rest.is_empty() {
                        return Ok(Progress::Drain(consumed));
                    }
                    if let Some(history) = &mut self.compact {
                        // Optimistic client writes may precede the switch marker.
                        if !history.started && rest.first() == Some(&0) {
                            history.started = true;
                            consumed += 1;
                            continue;
                        }
                        if history.started {
                            let Some(n) = history.decode(
                                rest,
                                decompressor,
                                self.high.as_mut(),
                                out,
                                remaining,
                            )?
                            else {
                                return Ok(Progress::NeedInput(consumed));
                            };
                            consumed += n;
                            continue;
                        }
                    }
                    let Some(frame) = frame::decode(rest, DEFAULT_MAX_FRAME_LEN)? else {
                        return Ok(Progress::NeedInput(consumed));
                    };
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
                            decode_data(
                                decompressor,
                                self.high.as_mut(),
                                &rest[frame.body],
                                out,
                                remaining,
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

pub(super) fn decode_data(
    codec: &mut Decompressor,
    high: Option<&mut Decompressor>,
    body: &[u8],
    out: &mut Vec<u8>,
    remaining: usize,
) -> Result<(), SessionError> {
    let limit = MAX_BATCH_LEN.min(remaining);
    match (high, body) {
        (Some(high), [adaptive::HIGH_STREAM, data @ ..]) => {
            if data.is_empty() {
                return Err(ProtocolError::Malformed("empty high stream batch").into());
            }
            high.decompress(data, out, limit.min(adaptive::MAX_HIGH_LEN))?;
        }
        _ => codec.decompress(body, out, limit)?,
    }
    Ok(())
}
