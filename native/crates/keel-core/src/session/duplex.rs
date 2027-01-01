//! A single-threaded duplex session for callers that serialise reads and writes.

use super::{
    Decoder, Encoder, OutputBuffer, Role, ServerHandshake, SessionConfig, SessionError,
    SessionStats, client_handshake,
};

/// A complete Keel session driven by explicit calls.
///
/// * [`write`](Self::write) encodes Minecraft bytes; the result accumulates in
///   [`wire`](Self::wire) and must be sent to the peer.
/// * [`read`](Self::read) decodes bytes from the peer; the result accumulates in
///   [`app`](Self::app) and must be passed on to Minecraft. On the server, reading the
///   client's hello also queues the server's reply in `wire`.
///
/// Any error poisons the session. If the error is [`SessionError::Rejected`], `wire`
/// still holds the rejection that should be flushed before the transport is closed.
#[derive(Debug)]
pub struct Session {
    role: Role,
    state: State,
    wire: OutputBuffer,
    app: OutputBuffer,
}

#[derive(Debug)]
enum State {
    AwaitingClientHello(ServerHandshake),
    Established { encoder: Encoder, decoder: Decoder },
    Failed(SessionStats),
}

impl Session {
    /// Creates a session for `role`. A client session queues its hello in `wire` at once.
    ///
    /// # Errors
    ///
    /// Fails if the local codec parameters are invalid.
    pub fn new(role: Role, config: SessionConfig) -> Result<Self, SessionError> {
        let mut wire = OutputBuffer::default();
        let state = match role {
            Role::Client => {
                let (hello, encoder, decoder) = client_handshake(config)?;
                wire.writer().extend_from_slice(&hello);
                State::Established { encoder, decoder }
            }
            Role::Server => {
                // Validate eagerly so that misconfiguration surfaces at creation time.
                config.codec.validate()?;
                State::AwaitingClientHello(ServerHandshake::new(config))
            }
        };
        Ok(Self {
            role,
            state,
            wire,
            app: OutputBuffer::default(),
        })
    }

    /// The role this session was created for.
    #[must_use]
    pub fn role(&self) -> Role {
        self.role
    }

    /// Returns `true` once Minecraft data may be written.
    #[must_use]
    pub fn is_established(&self) -> bool {
        matches!(self.state, State::Established { .. })
    }

    /// True only after validating the peer hello, even for an optimistic client.
    #[must_use]
    pub fn peer_accepted(&self) -> bool {
        matches!(&self.state, State::Established { decoder, .. } if decoder.ready())
    }

    /// Application features selected by the handshake.
    #[must_use]
    pub fn capabilities(&self) -> u32 {
        match &self.state {
            State::Established { decoder, .. } => decoder.capabilities(),
            _ => 0,
        }
    }

    /// Hints that the next [`write`](Self::write) is bandwidth-limited terrain.
    /// Only effective on an established server with adaptive compression agreed.
    /// A false hint cancels a pending hint; neither call emits bytes.
    pub fn set_bandwidth_limited(&mut self, limited: bool) {
        if let State::Established { encoder, .. } = &mut self.state {
            encoder.set_bandwidth_limited(limited);
        }
    }

    /// Encodes `payload` into frames queued in [`wire`](Self::wire).
    ///
    /// # Errors
    ///
    /// Fails before the server has received the client's hello, or if encoding fails.
    pub fn write(&mut self, payload: &[u8]) -> Result<(), SessionError> {
        let State::Established { encoder, decoder } = &mut self.state else {
            return Err(match self.state {
                State::Failed(_) => SessionError::Failed,
                _ => SessionError::NotEstablished,
            });
        };
        if self.role == Role::Client
            && decoder.capabilities() & super::CAPABILITY_COMPACT_UPLINK != 0
        {
            encoder.enable_uplink();
        }
        let result = encoder.encode(payload, self.wire.writer());
        self.poison_on_error(result)
    }

    /// Decodes `input` from the peer into [`app`](Self::app).
    ///
    /// # Errors
    ///
    /// Fails on protocol violations or a rejected handshake.
    pub fn read(&mut self, input: &[u8]) -> Result<(), SessionError> {
        self.read_inner(input, false).map(|_| ())
    }

    /// Reads a prefix, stopping between records so the caller can drain output.
    /// Returns the consumed byte count. Drain all of `app` before resubmitting the
    /// suffix. With undrained output the strict limits of [Self::read] apply.
    ///
    /// # Errors
    ///
    /// As for [Self::read].
    pub fn read_chunk(&mut self, input: &[u8]) -> Result<usize, SessionError> {
        self.read_inner(input, self.app.is_empty())
    }

    fn read_inner(&mut self, input: &[u8], streaming: bool) -> Result<usize, SessionError> {
        let result = match &mut self.state {
            State::Failed(_) => Err(SessionError::Failed),
            State::Established { decoder, .. } => decoder.feed(input, self.app.writer(), streaming),
            State::AwaitingClientHello(handshake) => match handshake.feed(input) {
                Ok(None) => Ok(input.len()),
                Ok(Some(accepted)) => {
                    self.wire.writer().extend_from_slice(&accepted.reply);
                    let mut decoder = accepted.decoder;
                    let result = decoder
                        .feed(&accepted.leftover, self.app.writer(), streaming)
                        .map(|n| input.len() - (accepted.leftover.len() - n));
                    self.state = State::Established {
                        encoder: accepted.encoder,
                        decoder,
                    };
                    result
                }
                Err(SessionError::Rejected { status, reply }) => {
                    self.wire.writer().extend_from_slice(&reply);
                    Err(SessionError::Rejected {
                        status,
                        reply: Vec::new(),
                    })
                }
                Err(other) => Err(other),
            },
        };
        self.poison_on_error(result)
    }

    /// Bytes to send to the peer.
    pub fn wire(&mut self) -> &mut OutputBuffer {
        &mut self.wire
    }

    /// Decoded Minecraft bytes to pass upstream.
    pub fn app(&mut self) -> &mut OutputBuffer {
        &mut self.app
    }

    /// Combined byte counters of both directions.
    #[must_use]
    pub fn stats(&self) -> SessionStats {
        match &self.state {
            State::AwaitingClientHello(_) => SessionStats::default(),
            State::Established { encoder, decoder } => encoder.stats() + decoder.stats(),
            State::Failed(stats) => *stats,
        }
    }

    fn poison_on_error<T>(&mut self, result: Result<T, SessionError>) -> Result<T, SessionError> {
        if result.is_err() {
            self.state = State::Failed(self.stats());
        }
        result
    }
}
