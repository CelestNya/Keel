//! zstd streaming contexts that flush per batch without ever ending the frame.

use zstd::stream::raw::{CParameter, DParameter, Decoder, Encoder, InBuffer, Operation, OutBuffer};

use super::CodecError;

/// Output space reserved per call into zstd. zstd makes progress with any amount
/// of space; this only bounds the number of round trips for large batches.
const OUT_CHUNK: usize = 32 * 1024;

pub(super) struct ZstdCompressor {
    inner: Encoder<'static>,
}

impl std::fmt::Debug for ZstdCompressor {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ZstdCompressor").finish_non_exhaustive()
    }
}

impl ZstdCompressor {
    pub(super) fn new(level: i8, window_log: u8) -> Result<Self, CodecError> {
        let mut inner = Encoder::new(i32::from(level)).map_err(CodecError::Compress)?;
        for parameter in [
            CParameter::WindowLog(u32::from(window_log)),
            CParameter::ChecksumFlag(false),
            CParameter::ContentSizeFlag(false),
            CParameter::DictIdFlag(false),
        ] {
            inner
                .set_parameter(parameter)
                .map_err(CodecError::Compress)?;
        }
        Ok(Self { inner })
    }

    pub(super) fn compress(&mut self, input: &[u8], out: &mut Vec<u8>) -> Result<(), CodecError> {
        let mut src = InBuffer::around(input);
        while src.pos() < input.len() {
            out.reserve(OUT_CHUNK);
            let pos = out.len();
            let mut dst = OutBuffer::around_pos(out, pos);
            self.inner
                .run(&mut src, &mut dst)
                .map_err(CodecError::Compress)?;
        }
        loop {
            out.reserve(OUT_CHUNK);
            let pos = out.len();
            let mut dst = OutBuffer::around_pos(out, pos);
            if self.inner.flush(&mut dst).map_err(CodecError::Compress)? == 0 {
                return Ok(());
            }
        }
    }
}

pub(super) struct ZstdDecompressor {
    inner: Decoder<'static>,
}

impl std::fmt::Debug for ZstdDecompressor {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ZstdDecompressor").finish_non_exhaustive()
    }
}

impl ZstdDecompressor {
    pub(super) fn new(window_log: u8) -> Result<Self, CodecError> {
        let mut inner = Decoder::new().map_err(CodecError::Decompress)?;
        inner
            .set_parameter(DParameter::WindowLogMax(u32::from(window_log)))
            .map_err(CodecError::Decompress)?;
        Ok(Self { inner })
    }

    pub(super) fn decompress(
        &mut self,
        input: &[u8],
        out: &mut Vec<u8>,
        limit: usize,
    ) -> Result<(), CodecError> {
        let start = out.len();
        let mut src = InBuffer::around(input);
        loop {
            out.reserve(OUT_CHUNK);
            let pos = out.len();
            let mut dst = OutBuffer::around_pos(out, pos);
            self.inner
                .run(&mut src, &mut dst)
                .map_err(CodecError::Decompress)?;
            // A completely filled buffer means zstd may still hold buffered output.
            let output_full = dst.pos() == dst.capacity();
            if out.len() - start > limit {
                return Err(CodecError::OutputLimit { limit });
            }
            if src.pos() == input.len() && !output_full {
                return Ok(());
            }
        }
    }
}
