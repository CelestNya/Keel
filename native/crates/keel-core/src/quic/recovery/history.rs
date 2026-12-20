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

    /// Reports can arrive out of order. Invalid cursors never change history.
    pub(super) fn acknowledge(&mut self, offset: u64) {
        if self.contains(offset) {
            let remaining = usize::try_from(self.end - offset).expect("bounded history");
            self.bytes.drain(..self.bytes.len() - remaining);
            // Hysteresis avoids reallocating on every report during a burst.
            let target = (remaining * 2).max(128 << 10);
            if self.bytes.capacity() > target * 2 {
                self.bytes.shrink_to(target.next_power_of_two());
            }
        }
    }

    /// Discard the confirmed prefix and return the remaining contiguous slices.
    /// A second interruption during replay can only move the cursor forward.
    pub(super) fn resume(&mut self, received: u64) -> Option<(&[u8], &[u8])> {
        if !self.contains(received) {
            return None;
        }
        self.acknowledge(received);
        Some(self.bytes.as_slices())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn progress_releases_burst_capacity_and_preserves_unconfirmed_bytes() {
        let mut history = History::default();
        history.append(&vec![1; CAPACITY]);
        history.append(b"tail");
        let cursor = CAPACITY as u64;
        history.acknowledge(cursor);
        history.acknowledge(cursor - 1);
        history.acknowledge(cursor + 5);
        assert!(history.bytes.capacity() <= 128 << 10);
        assert!(!history.contains(cursor - 1));
        let (a, b) = history.resume(cursor).unwrap();
        assert_eq!([a, b].concat(), b"tail");
    }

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
