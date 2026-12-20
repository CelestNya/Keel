//! A rolling suffix of the opaque stream, after framing, compression and encryption.

use std::collections::VecDeque;

// Covers two default QUIC send windows. Never guess when the peer is further behind.
const CAPACITY: usize = 2 << 20;

#[derive(Default)]
pub(super) struct History {
    bytes: VecDeque<u8>,
    end: u64,
}

impl History {
    pub(super) fn append(&mut self, bytes: &[u8]) {
        self.end += bytes.len() as u64;
        let tail = &bytes[bytes.len().saturating_sub(CAPACITY)..];
        let evict = (self.bytes.len() + tail.len()).saturating_sub(CAPACITY);
        self.bytes.drain(..evict);
        self.bytes.extend(tail);
    }

    pub(super) fn contains(&self, offset: u64) -> bool {
        (self.end - self.bytes.len() as u64..=self.end).contains(&offset)
    }

    /// Discard the confirmed prefix and return the remaining contiguous slices.
    /// A second interruption during replay can only move the cursor forward.
    pub(super) fn resume(&mut self, received: u64) -> Option<(&[u8], &[u8])> {
        let missing = usize::try_from(self.end.checked_sub(received)?).ok()?;
        let confirmed = self.bytes.len().checked_sub(missing)?;
        self.bytes.drain(..confirmed);
        Some(self.bytes.as_slices())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wrapped_suffix_rejects_gaps_rollback_and_future_offsets() {
        let mut history = History::default();
        history.append(&vec![1; CAPACITY]);
        history.append(b"tail");
        let end = CAPACITY as u64 + 4;
        assert!(history.resume(3).is_none());
        assert!(history.resume(end + 1).is_none());
        let (a, b) = history.resume(end - 5).unwrap();
        assert_eq!([a, b].concat(), b"\x01tail");
        assert!(history.resume(end - 6).is_none());
        let (a, b) = history.resume(end - 2).unwrap();
        assert_eq!([a, b].concat(), b"il");
        assert!(history.resume(end).is_some());
    }
}
