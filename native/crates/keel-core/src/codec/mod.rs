//! Batch compression with long-lived contexts.
//!
//! Each ordered history owns one [`Compressor`] / [`Decompressor`] pair for
//! its whole lifetime. Batches are flushed but never end the underlying zstd frame, so
//! later batches can reference data from earlier ones. That cross-packet context is
//! where most of the bandwidth savings over vanilla's per-packet zlib come from.

pub mod grid;
mod zstd;

use std::ops::RangeInclusive;

/// How one direction of a session compresses its frames.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CodecParams {
    /// Frames carry raw bytes.
    Identity,
    /// Frames carry flushed blocks of a single, never-ending zstd stream.
    Zstd {
        /// zstd compression level.
        level: i8,
        /// Base-2 logarithm of the match window. Determines decoder memory usage.
        window_log: u8,
    },
}

impl CodecParams {
    /// Compression levels accepted for zstd. Levels above 19 need excessive memory.
    pub const ZSTD_LEVELS: RangeInclusive<i8> = -7..=19;
    /// Window sizes accepted for zstd, from 1 KiB to 128 MiB.
    pub const ZSTD_WINDOW_LOGS: RangeInclusive<u8> = 10..=27;

    const ALGORITHM_IDENTITY: u8 = 0;
    const ALGORITHM_ZSTD: u8 = 1;

    /// Checks that the parameters are within the supported ranges.
    ///
    /// # Errors
    ///
    /// Returns [`CodecError::InvalidParams`] describing the offending field.
    pub fn validate(self) -> Result<Self, CodecError> {
        if let Self::Zstd { level, window_log } = self {
            if !Self::ZSTD_LEVELS.contains(&level) {
                return Err(CodecError::InvalidParams("zstd level out of range"));
            }
            if !Self::ZSTD_WINDOW_LOGS.contains(&window_log) {
                return Err(CodecError::InvalidParams("zstd window log out of range"));
            }
        }
        Ok(self)
    }

    /// Base-2 logarithm of the memory a decoder must reserve, or `0` for identity.
    #[must_use]
    pub const fn window_log(self) -> u8 {
        match self {
            Self::Identity => 0,
            Self::Zstd { window_log, .. } => window_log,
        }
    }

    /// Converts the wire triple `(algorithm, level, window_log)` into parameters.
    ///
    /// # Errors
    ///
    /// Fails for unknown algorithms. Ranges are checked separately by [`validate`].
    ///
    /// [`validate`]: Self::validate
    pub fn from_wire(
        algorithm: u8,
        level: i8,
        window_log: u8,
    ) -> Result<Self, crate::protocol::ProtocolError> {
        match algorithm {
            Self::ALGORITHM_IDENTITY => Ok(Self::Identity),
            Self::ALGORITHM_ZSTD => Ok(Self::Zstd { level, window_log }),
            other => Err(crate::protocol::ProtocolError::UnknownCodec(other)),
        }
    }

    /// Converts the parameters into the wire triple `(algorithm, level, window_log)`.
    #[must_use]
    pub const fn to_wire(self) -> (u8, i8, u8) {
        match self {
            Self::Identity => (Self::ALGORITHM_IDENTITY, 0, 0),
            Self::Zstd { level, window_log } => (Self::ALGORITHM_ZSTD, level, window_log),
        }
    }
}

/// Errors raised by compressors and decompressors.
#[derive(Debug, thiserror::Error)]
pub enum CodecError {
    /// The requested parameters are outside the supported ranges.
    #[error("invalid codec parameters: {0}")]
    InvalidParams(&'static str),
    /// The compressor reported an error.
    #[error("compression failed")]
    Compress(#[source] std::io::Error),
    /// The decompressor reported an error, usually because of corrupt input.
    #[error("decompression failed")]
    Decompress(#[source] std::io::Error),
    /// A single batch inflated beyond the configured limit.
    #[error("decompressed batch exceeds {limit} bytes")]
    OutputLimit {
        /// The configured limit.
        limit: usize,
    },
}

/// The sending half of a codec.
#[derive(Debug)]
pub struct Compressor(CompressorImpl);

#[derive(Debug)]
enum CompressorImpl {
    Identity,
    Zstd(zstd::ZstdCompressor),
}

impl Compressor {
    /// Creates a compressor for `params`.
    ///
    /// # Errors
    ///
    /// Fails if the parameters are invalid or zstd cannot allocate its context.
    pub fn new(params: CodecParams) -> Result<Self, CodecError> {
        Ok(Self(match params.validate()? {
            CodecParams::Identity => CompressorImpl::Identity,
            CodecParams::Zstd { level, window_log } => {
                CompressorImpl::Zstd(zstd::ZstdCompressor::new(level, window_log)?)
            }
        }))
    }

    /// Compresses `input` as one self-contained, flushed batch and appends it to `out`.
    ///
    /// # Errors
    ///
    /// Propagates compressor failures. The compressor must not be reused afterwards.
    pub fn compress(&mut self, input: &[u8], out: &mut Vec<u8>) -> Result<(), CodecError> {
        match &mut self.0 {
            CompressorImpl::Identity => {
                out.extend_from_slice(input);
                Ok(())
            }
            CompressorImpl::Zstd(inner) => inner.compress(input, out),
        }
    }
}

/// The receiving half of a codec.
#[derive(Debug)]
pub struct Decompressor(DecompressorImpl);

#[derive(Debug)]
enum DecompressorImpl {
    Identity,
    Zstd(zstd::ZstdDecompressor),
}

impl Decompressor {
    /// Creates a decompressor for data produced with `params`.
    ///
    /// `max_window_log` caps the memory the peer can make us allocate.
    ///
    /// # Errors
    ///
    /// Fails if the parameters are invalid, exceed `max_window_log`, or zstd cannot
    /// allocate its context.
    pub fn new(params: CodecParams, max_window_log: u8) -> Result<Self, CodecError> {
        if params.validate()?.window_log() > max_window_log {
            return Err(CodecError::InvalidParams(
                "window log exceeds the local limit",
            ));
        }
        Ok(Self(match params {
            CodecParams::Identity => DecompressorImpl::Identity,
            CodecParams::Zstd { window_log, .. } => {
                DecompressorImpl::Zstd(zstd::ZstdDecompressor::new(window_log)?)
            }
        }))
    }

    /// Decompresses one batch and appends the result to `out`.
    ///
    /// # Errors
    ///
    /// Fails on corrupt input or if the batch inflates beyond `limit` bytes.
    pub fn decompress(
        &mut self,
        input: &[u8],
        out: &mut Vec<u8>,
        limit: usize,
    ) -> Result<(), CodecError> {
        match &mut self.0 {
            DecompressorImpl::Identity if input.len() > limit => {
                Err(CodecError::OutputLimit { limit })
            }
            DecompressorImpl::Identity => {
                out.extend_from_slice(input);
                Ok(())
            }
            DecompressorImpl::Zstd(inner) => inner.decompress(input, out, limit),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ZSTD: CodecParams = CodecParams::Zstd {
        level: 3,
        window_log: 20,
    };

    fn sample_packet(seed: u8) -> Vec<u8> {
        // Resembles an entity movement packet: mostly constant with small deltas.
        let mut packet = b"\x2e\x00\x00\x01\x23minecraft:entity_position_sync".to_vec();
        packet.extend(std::iter::repeat_n(seed, 32));
        packet
    }

    #[test]
    fn round_trips_across_batches() {
        for params in [CodecParams::Identity, ZSTD] {
            let mut compressor = Compressor::new(params).unwrap();
            let mut decompressor = Decompressor::new(params, 27).unwrap();
            for seed in 0..32 {
                let packet = sample_packet(seed);
                let mut wire = Vec::new();
                compressor.compress(&packet, &mut wire).unwrap();
                let mut plain = Vec::new();
                decompressor.decompress(&wire, &mut plain, 1 << 20).unwrap();
                assert_eq!(plain, packet, "{params:?} batch {seed}");
            }
        }
    }

    #[test]
    fn context_carries_over_between_batches() {
        let mut compressor = Compressor::new(ZSTD).unwrap();
        let packet = sample_packet(7);
        let mut first = Vec::new();
        compressor.compress(&packet, &mut first).unwrap();
        let mut second = Vec::new();
        compressor.compress(&packet, &mut second).unwrap();
        assert!(
            second.len() < first.len() / 2,
            "{} vs {}",
            second.len(),
            first.len()
        );
    }

    #[test]
    fn handles_batches_larger_than_internal_buffers() {
        let input: Vec<u8> = (0..4 << 20).map(|i: u32| (i % 251) as u8).collect();
        let mut compressor = Compressor::new(ZSTD).unwrap();
        let mut wire = Vec::new();
        compressor.compress(&input, &mut wire).unwrap();
        let mut decompressor = Decompressor::new(ZSTD, 27).unwrap();
        let mut plain = Vec::new();
        decompressor.decompress(&wire, &mut plain, 8 << 20).unwrap();
        assert_eq!(plain, input);
    }

    #[test]
    fn enforces_output_limit() {
        let input = vec![0u8; 1 << 20];
        let mut compressor = Compressor::new(ZSTD).unwrap();
        let mut wire = Vec::new();
        compressor.compress(&input, &mut wire).unwrap();
        let mut decompressor = Decompressor::new(ZSTD, 27).unwrap();
        let err = decompressor
            .decompress(&wire, &mut Vec::new(), 1024)
            .unwrap_err();
        assert!(matches!(err, CodecError::OutputLimit { limit: 1024 }));
    }

    #[test]
    fn rejects_windows_above_local_limit() {
        let params = CodecParams::Zstd {
            level: 3,
            window_log: 26,
        };
        assert!(matches!(
            Decompressor::new(params, 24),
            Err(CodecError::InvalidParams(_))
        ));
    }

    #[test]
    fn validates_ranges() {
        assert!(
            CodecParams::Zstd {
                level: 20,
                window_log: 20
            }
            .validate()
            .is_err()
        );
        assert!(
            CodecParams::Zstd {
                level: 3,
                window_log: 9
            }
            .validate()
            .is_err()
        );
        assert!(CodecParams::Identity.validate().is_ok());
    }
}
