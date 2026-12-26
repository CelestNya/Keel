//! Optional second clientbound zstd history. A single-threaded zstd encoder
//! cannot change compression level in the middle of a frame.

use std::time::{Duration, Instant};

use crate::codec::{CodecError, CodecParams, Compressor};

// After a flush, DATA starts with a zstd block header (bits 1..2 = block
// type), or the initial magic 0x28. Type 3 is reserved, so this prefix can
// never collide with ordinary DATA, which stays byte-for-byte unchanged.
pub(super) const HIGH_STREAM: u8 = 0x06;

pub(super) fn high_codec(codec: CodecParams) -> Option<CodecParams> {
    match codec {
        CodecParams::Zstd {
            level: 3,
            window_log,
        } => Some(CodecParams::Zstd {
            level: 6,
            window_log: window_log.min(22),
        }),
        _ => None,
    }
}

pub(super) const MAX_HIGH_LEN: usize = 512 << 10;
const HINT_TTL: Duration = Duration::from_millis(250);
const ENCODE_BUDGET: Duration = Duration::from_millis(2);
const COOLDOWN: Duration = Duration::from_secs(1);

#[derive(Debug)]
pub(super) struct Adaptive {
    codec: CodecParams,
    high: Option<Compressor>,
    hint: Option<Instant>,
    slow_encode: Option<Instant>,
}

impl Adaptive {
    pub(super) fn new(codec: CodecParams) -> Self {
        Self {
            codec,
            high: None,
            hint: None,
            slow_encode: None,
        }
    }

    pub(super) fn set_bandwidth_limited(&mut self, limited: bool) {
        self.hint = limited.then(Instant::now);
    }

    /// Consume the hint even when this write bypasses compression.
    pub(super) fn select(&mut self, len: usize) -> Option<&mut Self> {
        let hinted = self.hint.take()?;
        self.eligible(len, hinted, Instant::now()).then_some(self)
    }

    fn eligible(&self, len: usize, hinted: Instant, now: Instant) -> bool {
        // Avoid spending a probe on tiny writes or blocking the event loop
        // for a multi-MiB packet. One probe costs at most one bounded encode.
        (4096..=MAX_HIGH_LEN).contains(&len)
            && now.duration_since(hinted) < HINT_TTL
            && self
                .slow_encode
                .is_none_or(|slow| now.duration_since(slow) >= COOLDOWN)
    }

    fn observe(&mut self, start: Instant, end: Instant) {
        if end.duration_since(start) > ENCODE_BUDGET {
            self.slow_encode = Some(end);
        }
    }

    pub(super) fn compress(&mut self, input: &[u8], out: &mut Vec<u8>) -> Result<(), CodecError> {
        let start = Instant::now();
        let high = match &mut self.high {
            Some(high) => high,
            None => self.high.insert(Compressor::new(self.codec)?),
        };
        out.push(HIGH_STREAM);
        high.compress(input, out)?;
        self.observe(start, Instant::now());
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stale_hints_and_slow_encodes_fall_back() {
        let mut adaptive = Adaptive::new(CodecParams::Zstd {
            level: 6,
            window_log: 20,
        });
        let start = Instant::now();
        assert!(!adaptive.eligible(4096, start, start + HINT_TTL));
        adaptive.observe(start, start + ENCODE_BUDGET);
        assert!(adaptive.eligible(4096, start, start + ENCODE_BUDGET));
        let end = start + ENCODE_BUDGET * 2;
        adaptive.observe(start, end);
        assert!(!adaptive.eligible(4096, end, end));
        let retry = end + COOLDOWN;
        assert!(adaptive.eligible(4096, retry, retry));
        assert!(!adaptive.eligible(4096, start, retry));
    }

    #[test]
    fn switches_reuse_one_bounded_high_history() {
        let codec = high_codec(CodecParams::Zstd {
            level: 3,
            window_log: 27,
        })
        .unwrap();
        assert_eq!(codec.window_log(), 22);
        let mut adaptive = Adaptive::new(codec);
        for len in [0, 16, 4095, MAX_HIGH_LEN + 1, usize::MAX] {
            adaptive.set_bandwidth_limited(true);
            assert!(adaptive.select(len).is_none());
            assert!(adaptive.select(4096).is_none());
        }
        assert!(adaptive.high.is_none());
        let mut reference = Compressor::new(codec).unwrap();
        for i in 0..128 {
            let data = [i; 4096];
            let mut expected = vec![HIGH_STREAM];
            reference.compress(&data, &mut expected).unwrap();
            let mut out = Vec::new();
            // Simulate a fresh hint after any cooldown, independent of host load.
            adaptive.slow_encode = None;
            adaptive.set_bandwidth_limited(true);
            adaptive
                .select(data.len())
                .unwrap()
                .compress(&data, &mut out)
                .unwrap();
            assert_eq!(out, expected);
            assert!(adaptive.select(data.len()).is_none());
        }
    }
}
