//! Replays recorded packets through different encodings.
//!
//! All schemes start from the same uncompressed packets and report how many bytes
//! the Minecraft stream would occupy on the wire (before TLS/QUIC or TCP/IP overhead).
//! zstd schemes use the real [`keel_core`] codec and are verified by decoding.

use std::fmt;
use std::io::Write;
use std::time::{Duration, Instant};

use flate2::Compression;
use flate2::write::ZlibEncoder;
use keel_core::codec::{CodecParams, Compressor, Decompressor};
use keel_core::protocol::frame::{self, FrameKind};
use keel_core::protocol::varint;
use keel_core::session::{
    CAPABILITY_COMPACT_DOWNLINK, CAPABILITY_COMPACT_UPLINK, MAX_BATCH_LEN, Role, Session,
    SessionConfig,
};

use crate::trace::{Record, Trace};

/// Vanilla's default `network-compression-threshold`.
pub const VANILLA_THRESHOLD: usize = 256;

/// zlib level of `java.util.zip.Deflater`'s default, which vanilla uses.
const VANILLA_ZLIB_LEVEL: u32 = 6;

/// An encoding of the Minecraft byte stream.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Scheme {
    /// Vanilla framing without compression (`network-compression-threshold=-1`).
    Raw,
    /// Vanilla: each packet of at least `threshold` bytes is zlib-compressed on its own.
    Vanilla {
        /// Smallest packet that gets compressed.
        threshold: usize,
    },
    /// Keel: uncompressed vanilla framing inside one zstd stream, flushed per batch.
    ZstdStream {
        /// zstd level.
        level: i8,
        /// zstd window log.
        window_log: u8,
    },
    /// Streaming zstd with a raw bypass for small batches.
    Keel {
        /// zstd level.
        level: i8,
        /// zstd window log.
        window_log: u8,
    },
    /// Negotiated compact server-to-client stream.
    CompactDownlink {
        /// zstd level for DATA batches.
        level: i8,
        /// zstd window log.
        window_log: u8,
    },
    /// Negotiated compact client-to-server stream.
    CompactUplink {
        /// zstd level for large batches.
        level: i8,
        /// zstd window log.
        window_log: u8,
    },
    /// Vanilla compression with a Keel zstd stream on top, i.e. without disabling
    /// vanilla compression first.
    VanillaThenZstd {
        /// Smallest packet that vanilla compresses.
        threshold: usize,
        /// zstd level.
        level: i8,
        /// zstd window log.
        window_log: u8,
    },
    /// Each packet compressed with zstd on its own, without shared context.
    ZstdPacket {
        /// zstd level.
        level: i8,
    },
}

impl fmt::Display for Scheme {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Raw => write!(f, "raw"),
            Self::Vanilla { threshold } => write!(f, "vanilla zlib (threshold {threshold})"),
            Self::ZstdStream { level, window_log } => {
                write!(f, "zstd stream (level {level}, window 2^{window_log})")
            }
            Self::Keel { level, window_log } => write!(
                f,
                "Keel (level {level}, window 2^{window_log}, raw <= {})",
                frame::RAW_LIMIT
            ),
            Self::CompactDownlink { level, window_log } => {
                write!(
                    f,
                    "Keel compact downlink (level {level}, window 2^{window_log})"
                )
            }
            Self::CompactUplink { level, window_log } => {
                write!(
                    f,
                    "Keel compact uplink (level {level}, window 2^{window_log})"
                )
            }
            Self::VanillaThenZstd {
                threshold,
                level,
                window_log,
            } => write!(
                f,
                "vanilla {threshold} + zstd stream (level {level}, window 2^{window_log})"
            ),
            Self::ZstdPacket { level } => write!(f, "zstd per packet (level {level})"),
        }
    }
}

/// The outcome of encoding one direction of a trace with one scheme.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BenchResult {
    /// The encoding.
    pub scheme: Scheme,
    /// Packets encoded.
    pub packets: u64,
    /// Batches (flushes) encoded.
    pub batches: u64,
    /// Uncompressed packet bytes, without length prefixes.
    pub payload_bytes: u64,
    /// Encoded stream bytes.
    pub output_bytes: u64,
    /// Time spent compressing, excluding verification.
    pub encode_time: Duration,
}

impl BenchResult {
    /// Encoded size relative to the uncompressed packets.
    #[must_use]
    #[allow(clippy::cast_precision_loss)]
    pub fn ratio(&self) -> f64 {
        if self.payload_bytes == 0 {
            return 0.0;
        }
        self.output_bytes as f64 / self.payload_bytes as f64
    }
}

/// Errors raised while benchmarking.
#[derive(Debug, thiserror::Error)]
pub enum BenchError {
    /// A negotiated session failed.
    #[error(transparent)]
    Session(#[from] keel_core::session::SessionError),
    /// The codec failed.
    #[error(transparent)]
    Codec(#[from] keel_core::codec::CodecError),
    /// zlib or standalone zstd compression failed.
    #[error("compression failed: {0}")]
    Io(#[from] std::io::Error),
    /// A zstd round trip did not reproduce its input.
    #[error("zstd round trip mismatch")]
    Mismatch,
}

/// Encodes `batches` (as returned by [`Trace::batches`]) with `scheme`.
///
/// # Errors
///
/// Fails if compression fails or a zstd stream does not decode to its input.
pub fn run(batches: &[Vec<&[u8]>], scheme: Scheme) -> Result<BenchResult, BenchError> {
    let mut result = BenchResult {
        scheme,
        packets: 0,
        batches: batches.len() as u64,
        payload_bytes: 0,
        output_bytes: 0,
        encode_time: Duration::ZERO,
    };
    for batch in batches {
        result.packets += batch.len() as u64;
        result.payload_bytes += batch.iter().map(|p| p.len() as u64).sum::<u64>();
    }

    if let Scheme::CompactUplink { level, window_log }
    | Scheme::CompactDownlink { level, window_log } = scheme
    {
        let downlink = matches!(scheme, Scheme::CompactDownlink { .. });
        let config = SessionConfig {
            capabilities: if downlink {
                CAPABILITY_COMPACT_DOWNLINK
            } else {
                CAPABILITY_COMPACT_UPLINK
            },
            codec: CodecParams::Zstd { level, window_log },
            max_peer_window_log: window_log,
        };
        let mut client = Session::new(Role::Client, config)?;
        let mut server = Session::new(Role::Server, config)?;
        server.read(&client.wire().take())?;
        client.read(&server.wire().take())?;
        let (mut sender, mut receiver) = if downlink {
            (server, client)
        } else {
            (client, server)
        };
        let mut framed = Vec::new();
        for batch in batches {
            framed.clear();
            let started = Instant::now();
            for packet in batch {
                raw_frame(packet, &mut framed);
            }
            sender.write(&framed)?;
            result.encode_time += started.elapsed();
            let size = sender.wire().len();
            result.output_bytes += size as u64;
            receiver.read(sender.wire().as_slice())?;
            sender.wire().consume(size);
            if receiver.app().as_slice() != framed {
                return Err(BenchError::Mismatch);
            }
            receiver.app().consume(framed.len());
        }
        return Ok(result);
    }
    let mut stream = match scheme {
        Scheme::ZstdStream {
            level, window_log, ..
        }
        | Scheme::Keel {
            level, window_log, ..
        }
        | Scheme::VanillaThenZstd {
            level, window_log, ..
        } => Some(ZstdStream::new(level, window_log)?),
        _ => None,
    };
    let mut framed = Vec::new();
    let mut out = Vec::new();
    for batch in batches {
        framed.clear();
        out.clear();
        let started = Instant::now();
        match scheme {
            Scheme::CompactUplink { .. } | Scheme::CompactDownlink { .. } => {
                unreachable!("handled by the negotiated session")
            }
            Scheme::Raw | Scheme::Keel { .. } | Scheme::ZstdStream { .. } => {
                batch
                    .iter()
                    .for_each(|packet| raw_frame(packet, &mut framed));
            }
            Scheme::Vanilla { threshold } | Scheme::VanillaThenZstd { threshold, .. } => {
                for packet in batch {
                    vanilla_frame(packet, threshold, &mut framed)?;
                }
            }
            Scheme::ZstdPacket { level } => {
                for packet in batch {
                    let compressed = zstd::bulk::compress(packet, i32::from(level))?;
                    put_len(&mut framed, compressed.len());
                    framed.extend_from_slice(&compressed);
                }
            }
        }
        let written = match &mut stream {
            Some(stream) => {
                stream.encode(&framed, &mut out, matches!(scheme, Scheme::Keel { .. }))?
            }
            None => framed.len(),
        };
        result.encode_time += started.elapsed();
        if let Some(stream) = &mut stream {
            stream.verify(&framed, &out)?;
        }
        result.output_bytes += written as u64;
    }
    Ok(result)
}

/// Runs every scheme on one direction of `trace`.
///
/// # Errors
///
/// See [`run`].
pub fn compare(
    trace: &Trace,
    sent: bool,
    schemes: &[Scheme],
) -> Result<Vec<BenchResult>, BenchError> {
    let batches = trace.batches(sent);
    schemes
        .iter()
        .map(|&scheme| run(&batches, scheme))
        .collect()
}

/// Packet counts and uncompressed bytes of one packet type.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TypeStats {
    /// Packet type name.
    pub name: String,
    /// Packets sent by the recording side.
    pub sent_packets: u64,
    /// Uncompressed bytes sent.
    pub sent_bytes: u64,
    /// Packets received by the recording side.
    pub received_packets: u64,
    /// Uncompressed bytes received.
    pub received_bytes: u64,
}

/// Totals per packet type, sorted by total bytes (largest first).
#[must_use]
pub fn summarize(trace: &Trace) -> Vec<TypeStats> {
    let mut stats: Vec<TypeStats> = trace
        .types
        .iter()
        .map(|name| TypeStats {
            name: name.clone(),
            ..TypeStats::default()
        })
        .collect();
    for record in &trace.records {
        if let Record::Packet {
            sent,
            type_id,
            data,
            ..
        } = record
        {
            let entry = &mut stats[*type_id as usize];
            if *sent {
                entry.sent_packets += 1;
                entry.sent_bytes += data.len() as u64;
            } else {
                entry.received_packets += 1;
                entry.received_bytes += data.len() as u64;
            }
        }
    }
    stats.sort_by_key(|s| std::cmp::Reverse(s.sent_bytes + s.received_bytes));
    stats
}

fn put_len(out: &mut Vec<u8>, len: usize) {
    varint::put(out, u32::try_from(len).expect("packet exceeds u32::MAX"));
}

fn raw_frame(packet: &[u8], out: &mut Vec<u8>) {
    put_len(out, packet.len());
    out.extend_from_slice(packet);
}

/// Mirrors `CompressionEncoder`: `len | data_len | data`, with `data_len = 0` for
/// packets below the threshold. Every packet uses a fresh deflate context.
fn vanilla_frame(packet: &[u8], threshold: usize, out: &mut Vec<u8>) -> std::io::Result<()> {
    if packet.len() < threshold {
        put_len(out, packet.len() + 1);
        out.push(0);
        out.extend_from_slice(packet);
        return Ok(());
    }
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::new(VANILLA_ZLIB_LEVEL));
    encoder.write_all(packet)?;
    let compressed = encoder.finish()?;
    let data_len = u32::try_from(packet.len()).expect("packet exceeds u32::MAX");
    put_len(out, varint::encoded_len(data_len) + compressed.len());
    varint::put(out, data_len);
    out.extend_from_slice(&compressed);
    Ok(())
}

/// One direction of a Keel session: frames carrying a never-ending zstd stream.
struct ZstdStream {
    compressor: Compressor,
    decompressor: Decompressor,
    scratch: Vec<u8>,
    decoded: Vec<u8>,
}

impl ZstdStream {
    fn new(level: i8, window_log: u8) -> Result<Self, BenchError> {
        let params = CodecParams::Zstd { level, window_log };
        Ok(Self {
            compressor: Compressor::new(params)?,
            decompressor: Decompressor::new(params, window_log)?,
            scratch: Vec::new(),
            decoded: Vec::new(),
        })
    }

    /// Mirrors `session::Encoder::encode`. Returns the number of bytes appended.
    fn encode(
        &mut self,
        payload: &[u8],
        out: &mut Vec<u8>,
        bypass: bool,
    ) -> Result<usize, BenchError> {
        let start = out.len();
        for chunk in payload.chunks(MAX_BATCH_LEN) {
            if bypass && chunk.len() <= frame::RAW_LIMIT {
                frame::put_header(out, FrameKind::Raw, chunk.len());
                out.extend_from_slice(chunk);
                continue;
            }
            self.scratch.clear();
            self.compressor.compress(chunk, &mut self.scratch)?;
            frame::put_header(out, FrameKind::Data, self.scratch.len());
            out.extend_from_slice(&self.scratch);
        }
        Ok(out.len() - start)
    }

    fn verify(&mut self, payload: &[u8], mut wire: &[u8]) -> Result<(), BenchError> {
        self.decoded.clear();
        while !wire.is_empty() {
            let frame = frame::decode(wire, frame::DEFAULT_MAX_FRAME_LEN)
                .ok()
                .flatten()
                .ok_or(BenchError::Mismatch)?;
            if frame.kind == FrameKind::Raw {
                self.decoded.extend_from_slice(&wire[frame.body]);
            } else {
                self.decompressor.decompress(
                    &wire[frame.body.clone()],
                    &mut self.decoded,
                    MAX_BATCH_LEN,
                )?;
            }
            wire = &wire[frame.consumed..];
        }
        if self.decoded == payload {
            Ok(())
        } else {
            Err(BenchError::Mismatch)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compact_downlink_starts_immediately_with_a_literal() {
        let batches = vec![vec![&[3, 1][..]]; 10];
        let result = run(
            &batches,
            Scheme::CompactDownlink {
                level: 3,
                window_log: 20,
            },
        )
        .unwrap();
        assert_eq!(result.output_bytes, 4 + 9);
    }

    #[test]
    fn compact_uplink_counts_switch_and_repeated_flushes() {
        let batches = vec![vec![&[3, 1][..]]; 10];
        let result = run(
            &batches,
            Scheme::CompactUplink {
                level: 3,
                window_log: 20,
            },
        )
        .unwrap();
        assert_eq!(result.output_bytes, 1 + 4 + 9);
        assert_eq!(result.batches, 10);
    }

    /// Packets resembling entity movement: small, repetitive, below the threshold.
    fn movement_batches() -> Vec<Vec<Vec<u8>>> {
        (0u32..200)
            .map(|tick| {
                (0u32..20)
                    .map(|entity| {
                        let mut packet = vec![0x2E];
                        packet.extend_from_slice(&(1000 + entity).to_be_bytes());
                        packet.extend_from_slice(&(tick % 7).to_be_bytes());
                        packet.extend_from_slice(&[0, 0, 1, 1]);
                        packet
                    })
                    .collect()
            })
            .collect()
    }

    fn borrow(batches: &[Vec<Vec<u8>>]) -> Vec<Vec<&[u8]>> {
        batches
            .iter()
            .map(|batch| batch.iter().map(Vec::as_slice).collect())
            .collect()
    }

    #[test]
    fn raw_counts_vanilla_framing() {
        let owned = vec![vec![vec![1u8; 10], vec![2u8; 200]]];
        let result = run(&borrow(&owned), Scheme::Raw).unwrap();
        assert_eq!(result.packets, 2);
        assert_eq!(result.payload_bytes, 210);
        assert_eq!(result.output_bytes, 1 + 10 + 2 + 200);
    }

    #[test]
    fn vanilla_only_compresses_large_packets() {
        let owned = vec![vec![vec![7u8; 100], vec![7u8; 1000]]];
        let result = run(&borrow(&owned), Scheme::Vanilla { threshold: 256 }).unwrap();
        // Small packet: len + data_len(0) + 100 bytes. Large one: a few dozen bytes.
        assert!(result.output_bytes > 102 && result.output_bytes < 102 + 50);
    }

    #[test]
    fn shared_context_beats_per_packet_compression() {
        let owned = movement_batches();
        let batches = borrow(&owned);
        let vanilla = run(&batches, Scheme::Vanilla { threshold: 256 }).unwrap();
        let stream = run(
            &batches,
            Scheme::ZstdStream {
                level: 3,
                window_log: 20,
            },
        )
        .unwrap();
        let per_packet = run(&batches, Scheme::ZstdPacket { level: 3 }).unwrap();
        assert!(stream.output_bytes * 4 < vanilla.output_bytes, "{stream:?}");
        assert!(per_packet.output_bytes > vanilla.output_bytes);
        assert_eq!(stream.batches, 200);
    }

    #[test]
    fn stacking_on_vanilla_still_round_trips() {
        let owned = vec![vec![vec![3u8; 5000]], vec![vec![4u8; 10]]];
        let result = run(
            &borrow(&owned),
            Scheme::VanillaThenZstd {
                threshold: 256,
                level: 1,
                window_log: 20,
            },
        )
        .unwrap();
        assert!(result.output_bytes > 0);
    }
}
