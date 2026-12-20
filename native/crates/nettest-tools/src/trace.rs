//! Reader for packet traces recorded by the mod.
//!
//! The format is defined by `dev.nettest.netty.TraceWriter`:
//!
//! ```text
//! Trace  := magic "NTTRACE\0" | version:u16 | side:u8 | start_millis:i64 | Record*
//! Record := 0x01 type_id:VarInt name_len:VarInt name     defines a packet type name
//!         | 0x02 time type_id:VarInt len:VarInt bytes    packet sent (packet id + payload)
//!         | 0x03 time type_id:VarInt len:VarInt bytes    packet received
//!         | 0x04 time                                    outbound flush
//!         | 0x05 time                                    end of an inbound read batch
//! time   := microseconds since the start, unsigned LEB128
//! ```
//!
//! Header integers are big-endian. Packet bytes are uncompressed and exclude vanilla's
//! length prefix, i.e. exactly what vanilla's compression handler receives.

use std::path::Path;

/// Magic bytes at the start of every trace.
pub const MAGIC: [u8; 8] = *b"NTTRACE\0";

/// The only format version understood by this reader.
pub const VERSION: u16 = 1;

/// One event of a trace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Record {
    /// A serialized packet.
    Packet {
        /// Microseconds since the start of the recording.
        time_us: u64,
        /// Whether the recording side sent the packet.
        sent: bool,
        /// Index into [`Trace::types`].
        type_id: u32,
        /// Packet id and payload, uncompressed.
        data: Vec<u8>,
    },
    /// The recording side flushed its outbound stream: the end of a sent batch.
    Flush {
        /// Microseconds since the start of the recording.
        time_us: u64,
    },
    /// The recording side finished processing one read from the transport.
    ReadComplete {
        /// Microseconds since the start of the recording.
        time_us: u64,
    },
}

impl Record {
    /// Microseconds since the start of the recording.
    #[must_use]
    pub fn time_us(&self) -> u64 {
        match self {
            Self::Packet { time_us, .. }
            | Self::Flush { time_us }
            | Self::ReadComplete { time_us } => *time_us,
        }
    }
}

/// A fully parsed trace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Trace {
    /// Whether the recording side was the server.
    pub server: bool,
    /// Wall-clock start of the recording, in milliseconds since the Unix epoch.
    pub start_millis: i64,
    /// Packet type names, indexed by `type_id`.
    pub types: Vec<String>,
    /// Events in recording order.
    pub records: Vec<Record>,
    /// Whether the file ended in the middle of a record, e.g. after a crash.
    pub truncated: bool,
}

/// Errors raised while reading a trace.
#[derive(Debug, thiserror::Error)]
pub enum TraceError {
    /// The file could not be read.
    #[error("cannot read trace: {0}")]
    Io(#[from] std::io::Error),
    /// The file does not start with the trace magic.
    #[error("not a NetTest trace")]
    BadMagic,
    /// The trace was written by an incompatible version.
    #[error("unsupported trace version {0}")]
    UnsupportedVersion(u16),
    /// The content is malformed.
    #[error("corrupt trace at byte {offset}: {reason}")]
    Corrupt {
        /// Offset of the offending record.
        offset: usize,
        /// What was wrong.
        reason: &'static str,
    },
}

const HEADER_LEN: usize = MAGIC.len() + 2 + 1 + 8;

impl Trace {
    /// Reads and parses the trace at `path`.
    ///
    /// # Errors
    ///
    /// See [`Trace::parse`].
    pub fn read(path: impl AsRef<Path>) -> Result<Self, TraceError> {
        Self::parse(&std::fs::read(path)?)
    }

    /// Parses a trace. A record cut off at the end of the input is dropped and
    /// reported through [`Trace::truncated`].
    ///
    /// # Errors
    ///
    /// Fails on a bad header, an unknown record kind or an undefined packet type.
    pub fn parse(bytes: &[u8]) -> Result<Self, TraceError> {
        if bytes.len() < HEADER_LEN || bytes[..MAGIC.len()] != MAGIC {
            return Err(TraceError::BadMagic);
        }
        let version = u16::from_be_bytes([bytes[8], bytes[9]]);
        if version != VERSION {
            return Err(TraceError::UnsupportedVersion(version));
        }
        let mut start = [0; 8];
        start.copy_from_slice(&bytes[11..HEADER_LEN]);
        let mut trace = Self {
            server: bytes[10] != 0,
            start_millis: i64::from_be_bytes(start),
            types: Vec::new(),
            records: Vec::new(),
            truncated: false,
        };

        let mut pos = HEADER_LEN;
        while pos < bytes.len() {
            let offset = pos;
            match trace.parse_record(bytes, &mut pos) {
                Ok(()) => {}
                Err(Incomplete::Eof) => {
                    trace.truncated = true;
                    break;
                }
                Err(Incomplete::Corrupt(reason)) => {
                    return Err(TraceError::Corrupt { offset, reason });
                }
            }
        }
        Ok(trace)
    }

    fn parse_record(&mut self, bytes: &[u8], pos: &mut usize) -> Result<(), Incomplete> {
        let kind = take(bytes, pos, 1)?[0];
        match kind {
            1 => {
                let id = varint(bytes, pos)?;
                let len = len(varint(bytes, pos)?)?;
                let name = std::str::from_utf8(take(bytes, pos, len)?)
                    .map_err(|_| Incomplete::Corrupt("type name is not UTF-8"))?;
                if usize::try_from(id).ok() != Some(self.types.len()) {
                    return Err(Incomplete::Corrupt("type ids must be sequential"));
                }
                self.types.push(name.to_owned());
            }
            2 | 3 => {
                let time_us = varint(bytes, pos)?;
                let type_id = u32::try_from(varint(bytes, pos)?)
                    .map_err(|_| Incomplete::Corrupt("type id too large"))?;
                if type_id as usize >= self.types.len() {
                    return Err(Incomplete::Corrupt("undefined packet type"));
                }
                let len = len(varint(bytes, pos)?)?;
                let data = take(bytes, pos, len)?.to_vec();
                self.records.push(Record::Packet {
                    time_us,
                    sent: kind == 2,
                    type_id,
                    data,
                });
            }
            4 => {
                let time_us = varint(bytes, pos)?;
                self.records.push(Record::Flush { time_us });
            }
            5 => {
                let time_us = varint(bytes, pos)?;
                self.records.push(Record::ReadComplete { time_us });
            }
            _ => return Err(Incomplete::Corrupt("unknown record kind")),
        }
        Ok(())
    }

    /// The name of packet type `type_id`.
    #[must_use]
    pub fn type_name(&self, type_id: u32) -> &str {
        self.types.get(type_id as usize).map_or("?", String::as_str)
    }

    /// Recording length in microseconds.
    #[must_use]
    pub fn duration_us(&self) -> u64 {
        self.records.last().map_or(0, Record::time_us)
    }

    /// Splits the packets of one direction into batches.
    ///
    /// Sent packets end a batch at each flush, received packets at each completed
    /// read. A trailing batch without marker is included.
    #[must_use]
    pub fn batches(&self, sent: bool) -> Vec<Vec<&[u8]>> {
        let mut batches = Vec::new();
        let mut current = Vec::new();
        for record in &self.records {
            match record {
                Record::Packet {
                    sent: direction,
                    data,
                    ..
                } if *direction == sent => current.push(data.as_slice()),
                Record::Flush { .. } | Record::ReadComplete { .. }
                    if matches!(record, Record::Flush { .. }) == sent && !current.is_empty() =>
                {
                    batches.push(std::mem::take(&mut current));
                }
                _ => {}
            }
        }
        if !current.is_empty() {
            batches.push(current);
        }
        batches
    }
}

enum Incomplete {
    Eof,
    Corrupt(&'static str),
}

fn take<'a>(bytes: &'a [u8], pos: &mut usize, len: usize) -> Result<&'a [u8], Incomplete> {
    let end = pos.checked_add(len).ok_or(Incomplete::Eof)?;
    let slice = bytes.get(*pos..end).ok_or(Incomplete::Eof)?;
    *pos = end;
    Ok(slice)
}

fn varint(bytes: &[u8], pos: &mut usize) -> Result<u64, Incomplete> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let byte = take(bytes, pos, 1)?[0];
        value |= u64::from(byte & 0x7F) << shift;
        if byte & 0x80 == 0 {
            return Ok(value);
        }
    }
    Err(Incomplete::Corrupt("varint too long"))
}

fn len(value: u64) -> Result<usize, Incomplete> {
    usize::try_from(value).map_err(|_| Incomplete::Corrupt("length too large"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn header() -> Vec<u8> {
        let mut bytes = MAGIC.to_vec();
        bytes.extend_from_slice(&VERSION.to_be_bytes());
        bytes.push(1);
        bytes.extend_from_slice(&42i64.to_be_bytes());
        bytes
    }

    #[test]
    fn rejects_foreign_files() {
        assert!(matches!(Trace::parse(b"hello"), Err(TraceError::BadMagic)));
        let mut bytes = header();
        bytes[9] = 9;
        assert!(matches!(
            Trace::parse(&bytes),
            Err(TraceError::UnsupportedVersion(9))
        ));
    }

    #[test]
    fn tolerates_truncation_but_not_corruption() {
        let mut bytes = header();
        bytes.extend_from_slice(&[1, 0, 1, b'a', 2, 5, 0, 3, 9, 9]);
        let trace = Trace::parse(&bytes).unwrap();
        assert!(trace.truncated);
        assert!(trace.server);
        assert_eq!(trace.start_millis, 42);
        assert_eq!(trace.types, ["a"]);
        assert!(trace.records.is_empty());

        let mut bytes = header();
        bytes.extend_from_slice(&[2, 0, 7, 0]);
        assert!(matches!(
            Trace::parse(&bytes),
            Err(TraceError::Corrupt { offset: 19, .. })
        ));
    }

    #[test]
    fn batches_follow_markers() {
        let mut bytes = header();
        bytes.extend_from_slice(&[1, 0, 1, b'p']);
        for record in [
            &[2, 1, 0, 1, 10][..],
            &[2, 2, 0, 1, 11],
            &[3, 3, 0, 1, 20],
            &[4, 4],
            &[5, 5],
            &[2, 6, 0, 1, 12],
        ] {
            bytes.extend_from_slice(record);
        }
        let trace = Trace::parse(&bytes).unwrap();
        assert_eq!(trace.duration_us(), 6);
        let sent: Vec<Vec<&[u8]>> = vec![vec![&[10], &[11]], vec![&[12]]];
        assert_eq!(trace.batches(true), sent);
        let received: Vec<Vec<&[u8]>> = vec![vec![&[20]]];
        assert_eq!(trace.batches(false), received);
    }
}
