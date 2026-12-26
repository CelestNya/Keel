//! An append-at-the-back, drain-from-the-front byte queue.

/// Bytes produced by a [`Session`](super::Session) that the caller has not taken yet.
///
/// Draining only advances a cursor; storage is reclaimed once the buffer empties or
/// the consumed prefix dominates, so steady-state operation does not allocate.
#[derive(Debug, Default)]
pub struct OutputBuffer {
    data: Vec<u8>,
    read: usize,
}

impl OutputBuffer {
    /// Number of bytes waiting to be taken.
    #[must_use]
    pub fn len(&self) -> usize {
        self.data.len() - self.read
    }

    /// Returns `true` if no bytes are waiting.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// The waiting bytes.
    #[must_use]
    pub fn as_slice(&self) -> &[u8] {
        &self.data[self.read..]
    }

    /// Marks the first `n` waiting bytes as taken.
    ///
    /// # Panics
    ///
    /// Panics if `n` exceeds [`len`](Self::len).
    pub fn consume(&mut self, n: usize) {
        assert!(n <= self.len(), "consumed {n} of {} bytes", self.len());
        self.read += n;
        if self.read == self.data.len() {
            self.data.clear();
            // Release one-off login bursts without reallocating on ordinary batches.
            if self.data.capacity() > 1 << 20 {
                self.data = Vec::new();
            }
            self.read = 0;
        }
    }

    /// Copies as many waiting bytes as fit into `dst`, consumes them and returns the count.
    pub fn drain_into(&mut self, dst: &mut [u8]) -> usize {
        let n = dst.len().min(self.len());
        dst[..n].copy_from_slice(&self.data[self.read..self.read + n]);
        self.consume(n);
        n
    }

    /// Takes all waiting bytes.
    pub fn take(&mut self) -> Vec<u8> {
        let mut data = std::mem::take(&mut self.data);
        data.drain(..std::mem::take(&mut self.read));
        data
    }

    /// Returns the backing vector for appending, compacting a large consumed prefix first.
    pub(super) fn writer(&mut self) -> &mut Vec<u8> {
        if self.read > 0 && self.read >= self.data.len() / 2 {
            self.data.drain(..self.read);
            self.read = 0;
        }
        &mut self.data
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn oversized_storage_is_released_only_after_the_last_read() {
        let mut buf = OutputBuffer::default();
        buf.writer().resize((1 << 20) + 1, 7);
        buf.consume(1 << 20);
        assert_eq!(buf.as_slice(), &[7]);
        buf.consume(1);
        assert_eq!(buf.data.capacity(), 0);
    }

    #[test]
    fn drains_in_order_and_reclaims_storage() {
        let mut buf = OutputBuffer::default();
        buf.writer().extend_from_slice(b"hello world");
        let mut dst = [0u8; 5];
        assert_eq!(buf.drain_into(&mut dst), 5);
        assert_eq!(&dst, b"hello");
        assert_eq!(buf.as_slice(), b" world");
        buf.writer().extend_from_slice(b"!");
        assert_eq!(buf.take(), b" world!");
        assert!(buf.is_empty());
    }
}
