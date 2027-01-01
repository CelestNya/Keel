//! The sending half of a session.

use super::{MAX_BATCH_LEN, SessionError, SessionStats, adaptive::Adaptive, compact};
use crate::codec::{CodecParams, Compressor};
use crate::protocol::frame::{self, FrameKind};

/// Encodes Minecraft bytes into Keel data frames.
#[derive(Debug)]
pub struct Encoder {
    compressor: Compressor,
    adaptive: Option<Box<Adaptive>>,
    compact: Option<Box<compact::History>>,
    scratch: Vec<u8>,
    wire_bytes: u64,
    app_bytes: u64,
}

impl Encoder {
    pub(super) fn new(
        compressor: Compressor,
        handshake_bytes: usize,
        high: Option<CodecParams>,
    ) -> Self {
        Self {
            compressor,
            adaptive: high.map(|codec| Box::new(Adaptive::new(codec))),
            compact: None,
            scratch: Vec::new(),
            wire_bytes: handshake_bytes as u64,
            app_bytes: 0,
        }
    }

    pub(super) fn enable_uplink(&mut self) {
        self.compact.get_or_insert_with(Box::default);
    }

    pub(super) fn enable_downlink(&mut self) {
        self.compact = Some(Box::new(compact::History::downlink()));
    }

    /// Requests high compression for the next terrain write if negotiated by
    /// the server. Passing false cancels the request without resetting history.
    pub fn set_bandwidth_limited(&mut self, limited: bool) {
        if let Some(adaptive) = &mut self.adaptive {
            adaptive.set_bandwidth_limited(limited);
        }
    }

    /// Encodes `payload` as one batch (split into several frames if it exceeds
    /// [`MAX_BATCH_LEN`]) and appends the frames to `out`.
    ///
    /// Callers should hand over everything that was written between two flushes in a
    /// single call: larger batches compress better and cost fewer frame headers.
    ///
    /// # Errors
    ///
    /// Propagates compressor failures, after which the encoder must be discarded.
    pub fn encode(&mut self, payload: &[u8], out: &mut Vec<u8>) -> Result<(), SessionError> {
        let start = out.len();
        let mut high = self.adaptive.as_mut().and_then(|a| a.select(payload.len()));
        for batch in payload.chunks(MAX_BATCH_LEN) {
            if let Some(history) = &mut self.compact {
                if history.try_raw(batch, out) {
                    continue;
                }
            } else if batch.len() <= frame::RAW_LIMIT {
                frame::put_header(out, FrameKind::Raw, batch.len());
                out.extend_from_slice(batch);
                continue;
            }
            self.scratch.clear();
            match high.take() {
                Some(adaptive) => adaptive.compress(batch, &mut self.scratch)?,
                None => self.compressor.compress(batch, &mut self.scratch)?,
            }
            if let Some(history) = &mut self.compact {
                history.encode_data(&self.scratch, out);
            } else {
                frame::put_header(out, FrameKind::Data, self.scratch.len());
                out.extend_from_slice(&self.scratch);
            }
        }
        self.app_bytes += payload.len() as u64;
        self.wire_bytes += (out.len() - start) as u64;
        Ok(())
    }

    /// Byte counters of this half.
    #[must_use]
    pub fn stats(&self) -> SessionStats {
        SessionStats {
            wire_bytes_out: self.wire_bytes,
            app_bytes_out: self.app_bytes,
            ..SessionStats::default()
        }
    }
}
