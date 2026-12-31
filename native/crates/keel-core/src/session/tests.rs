use super::*;
use crate::codec::CodecParams;
use crate::protocol::frame::{self, FrameKind};
use crate::protocol::{HelloStatus, ProtocolError};

const ZSTD: CodecParams = CodecParams::Zstd {
    level: 3,
    window_log: 20,
};

fn config(codec: CodecParams) -> SessionConfig {
    SessionConfig {
        codec,
        capabilities: 0,
        max_peer_window_log: 24,
    }
}

/// Moves everything queued in `from.wire` into `to.read`, optionally in tiny slices.
fn pump(from: &mut Session, to: &mut Session, slice: usize) -> Result<(), SessionError> {
    let bytes = from.wire().take();
    for chunk in bytes.chunks(slice.max(1)) {
        to.read(chunk)?;
    }
    Ok(())
}

fn packets() -> Vec<Vec<u8>> {
    (0u8..64)
        .map(|i| {
            let mut packet = vec![0x2E, i];
            packet.extend_from_slice(b"minecraft:block_update");
            packet.extend(std::iter::repeat_n(i % 7, 40));
            packet
        })
        .collect()
}

#[test]
fn exchanges_data_in_both_directions() {
    for codec in [CodecParams::Identity, ZSTD] {
        let mut client = Session::new(Role::Client, config(codec)).unwrap();
        let mut server = Session::new(Role::Server, config(codec)).unwrap();

        // The client writes optimistically before the server has even answered.
        client.write(b"handshake").unwrap();
        pump(&mut client, &mut server, usize::MAX).unwrap();
        assert!(server.is_established());
        assert_eq!(server.app().take(), b"handshake");

        for packet in packets() {
            server.write(&packet).unwrap();
            pump(&mut server, &mut client, usize::MAX).unwrap();
            assert_eq!(client.app().take(), packet, "{codec:?}");
        }
    }
}

#[test]
fn tolerates_arbitrary_fragmentation() {
    let mut client = Session::new(Role::Client, config(ZSTD)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    let all: Vec<u8> = packets().concat();

    client.write(&all).unwrap();
    pump(&mut client, &mut server, 1).unwrap();
    assert_eq!(server.app().take(), all);

    assert!(server.peer_accepted());
    assert!(!client.peer_accepted());
    server.write(&all).unwrap();
    pump(&mut server, &mut client, 3).unwrap();
    assert!(client.peer_accepted());
    assert_eq!(client.app().take(), all);
}

#[test]
fn compresses_repetitive_traffic() {
    let mut client = Session::new(Role::Client, config(ZSTD)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    client.write(b"hi").unwrap();
    pump(&mut client, &mut server, usize::MAX).unwrap();

    for packet in packets() {
        server.write(&packet).unwrap();
    }
    pump(&mut server, &mut client, usize::MAX).unwrap();
    let stats = server.stats();
    assert!(
        stats.wire_bytes_out * 4 < stats.app_bytes_out,
        "expected at least 4x compression, got {stats:?}"
    );
    assert_eq!(client.stats().app_bytes_in, stats.app_bytes_out);
}

#[test]
fn server_cannot_write_before_hello() {
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    assert!(matches!(
        server.write(b"x"),
        Err(SessionError::NotEstablished)
    ));
}

#[test]
fn server_rejects_oversized_window_and_client_sees_it() {
    let greedy = CodecParams::Zstd {
        level: 3,
        window_log: 27,
    };
    let mut client = Session::new(Role::Client, config(greedy)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();

    let err = pump(&mut client, &mut server, usize::MAX).unwrap_err();
    assert!(matches!(
        err,
        SessionError::Rejected {
            status: HelloStatus::CodecRejected,
            ..
        }
    ));
    assert!(
        !server.wire().is_empty(),
        "rejection must still be delivered"
    );
    assert!(matches!(server.write(b"x"), Err(SessionError::Failed)));

    let err = pump(&mut server, &mut client, usize::MAX).unwrap_err();
    assert!(matches!(
        err,
        SessionError::Rejected {
            status: HelloStatus::CodecRejected,
            ..
        }
    ));
}

#[test]
fn server_refuses_vanilla_traffic() {
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    let vanilla_handshake = [0x10, 0x00, 0xFD, 0x05];
    let err = server.read(&vanilla_handshake).unwrap_err();
    assert!(matches!(
        err,
        SessionError::Protocol(ProtocolError::BadMagic)
    ));
    assert!(server.wire().is_empty());
}

#[test]
fn corrupt_frames_poison_the_session() {
    let mut client = Session::new(Role::Client, config(ZSTD)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    pump(&mut client, &mut server, usize::MAX).unwrap();
    pump(&mut server, &mut client, usize::MAX).unwrap();

    assert!(client.read(&[0x03, 0x01, 0xDE, 0xAD]).is_err());
    assert!(matches!(client.read(&[]), Err(SessionError::Failed)));
}

#[test]
fn bounds_aggregate_expansion_before_returning_to_java() {
    let mut client = Session::new(Role::Client, config(ZSTD)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    let data = vec![0; MAX_BATCH_LEN];
    for _ in 0..5 {
        client.write(&data).unwrap();
    }
    let result = pump(&mut client, &mut server, usize::MAX);
    assert!(matches!(
        result,
        Err(SessionError::Codec(CodecError::OutputLimit { .. }))
    ));
    assert!(!server.is_established());
}

#[test]
fn tiny_batches_preserve_stream_history_and_size_limits() {
    use crate::protocol::frame::RAW_LIMIT;
    let mut client = Session::new(Role::Client, config(ZSTD)).unwrap();
    let mut server = Session::new(Role::Server, config(ZSTD)).unwrap();
    pump(&mut client, &mut server, 1).unwrap();
    for len in [512, 1, RAW_LIMIT, RAW_LIMIT + 1, 512] {
        let batch = vec![7; len];
        client.write(&batch).unwrap();
        let wire = client.wire().as_slice();
        let header = frame::decode(wire, 1024).unwrap().unwrap();
        if len <= RAW_LIMIT {
            assert_eq!(header.kind, FrameKind::Raw);
            assert_eq!(wire.len(), len + 2);
        } else {
            assert_eq!(header.kind, FrameKind::Data);
        }
        pump(&mut client, &mut server, 1).unwrap();
        assert_eq!(server.app().take(), batch);
    }
    assert!(frame::decode(&[1, 2], 1024).is_err());
    assert!(server.read(&[18, 2]).is_err());
}

#[test]
fn features_require_both_peers_and_a_complete_reply() {
    for (offer, supported, agreed) in [(0, 1, 0), (1, 0, 0), (5, 3, 1), (1, 1, 1)] {
        let mut client = Session::new(
            Role::Client,
            SessionConfig {
                capabilities: offer,
                ..config(ZSTD)
            },
        )
        .unwrap();
        let mut server = Session::new(
            Role::Server,
            SessionConfig {
                capabilities: supported,
                ..config(ZSTD)
            },
        )
        .unwrap();
        assert_eq!(client.capabilities(), 0);
        assert_eq!(server.capabilities(), 0);
        pump(&mut client, &mut server, 1).unwrap();
        assert_eq!(server.capabilities(), agreed);
        assert_eq!(client.capabilities(), 0);
        pump(&mut server, &mut client, 1).unwrap();
        assert_eq!(client.capabilities(), agreed);
    }
}

fn connected(codec: CodecParams, offer: u32, support: u32) -> (Session, Session) {
    let mut client = Session::new(
        Role::Client,
        SessionConfig {
            capabilities: offer,
            ..config(ZSTD)
        },
    )
    .unwrap();
    let mut server = Session::new(
        Role::Server,
        SessionConfig {
            capabilities: support,
            ..config(codec)
        },
    )
    .unwrap();
    pump(&mut client, &mut server, 7).unwrap();
    pump(&mut server, &mut client, 7).unwrap();
    (client, server)
}

#[test]
fn compact_uplink_waits_for_acceptance_and_never_changes_downlink() {
    let cap = CAPABILITY_COMPACT_UPLINK;
    for (offer, support) in [(cap, 0), (0, cap), (cap, cap)] {
        let mut client = Session::new(
            Role::Client,
            SessionConfig {
                capabilities: offer,
                ..config(ZSTD)
            },
        )
        .unwrap();
        let mut server = Session::new(
            Role::Server,
            SessionConfig {
                capabilities: support,
                ..config(ZSTD)
            },
        )
        .unwrap();
        let payload = [2, 3, 1];
        let raw = [4, 2, 2, 3, 1];
        client.write(&payload).unwrap();
        assert!(client.wire().as_slice().ends_with(&raw));
        pump(&mut client, &mut server, 64).unwrap();
        assert_eq!(server.app().take(), payload);
        client.write(&payload).unwrap();
        assert_eq!(client.wire().as_slice(), raw);
        pump(&mut server, &mut client, 1).unwrap();
        client.write(&payload).unwrap();
        client.write(&payload).unwrap();
        if offer & support != 0 {
            assert_eq!(
                client.wire().as_slice(),
                [raw.as_slice(), &[0, 10, 2, 3, 1, 0]].concat()
            );
        } else {
            assert_eq!(client.wire().as_slice(), raw.repeat(3));
        }
        pump(&mut client, &mut server, 2).unwrap();
        assert_eq!(server.app().take(), payload.repeat(3));
        server.write(&payload).unwrap();
        assert_eq!(server.wire().as_slice(), raw);
        assert!(client.read(&[0]).is_err());
    }
}

#[test]
fn compact_uplink_preserves_interleaved_histories_and_fragmented_batches() {
    let cap = CAPABILITY_COMPACT_UPLINK;
    for codec in [ZSTD, CodecParams::Identity] {
        let (mut client, mut server) = connected(codec, cap, cap);
        let mut original = Vec::new();
        for n in [
            2, 6, 27, 43, 512, 2, 6, 27, 43, 512, 1, 4, 5, 16, 17, 32, 33, 48, 49, 8192,
        ] {
            let mut batch = vec![17; n];
            for i in [0, n - 1, n / 2, n / 2] {
                batch[i] = 85;
                client.write(&batch).unwrap();
                original.extend_from_slice(&batch);
            }
        }
        pump(&mut client, &mut server, 1).unwrap();
        assert_eq!(server.app().take(), original);
        assert_eq!(client.stats().wire_bytes_out, server.stats().wire_bytes_in);
        assert_eq!(client.stats().app_bytes_out, server.stats().app_bytes_in);
    }
}

#[test]
fn compact_uplink_validates_history_masks_and_output_limits() {
    let cap = CAPABILITY_COMPACT_UPLINK;
    for bad in [
        &[0][..],
        &[7],
        &[10, 1, 2, 3, 4, 8],
        &[10, 1, 2, 3, 4, 0],
        &[10, 1, 2, 3, 4, 3],
    ] {
        let (_, mut server) = connected(ZSTD, cap, cap);
        server.read(&[0]).unwrap();
        assert!(matches!(server.read(bad), Err(SessionError::Protocol(_))));
        assert!(matches!(server.read(&[]), Err(SessionError::Failed)));
    }
    let (_, mut server) = connected(ZSTD, cap, cap);
    let mut wire = vec![0];
    crate::protocol::varint::put(&mut wire, (8 << 20) + 56);
    assert!(matches!(
        server.read(&wire),
        Err(SessionError::Protocol(ProtocolError::FrameTooLarge { .. }))
    ));
    let (_, mut server) = connected(ZSTD, cap, cap);
    server.read(&[0, 55]).unwrap();
    server.read(&[1; 48]).unwrap();
    assert!(matches!(
        server.read(&vec![3; (16 << 20) / 48]),
        Err(SessionError::Codec(CodecError::OutputLimit { .. }))
    ));
}

#[test]
fn compact_downlink_requires_both_peers_and_keeps_uplink_independent() {
    let cap = CAPABILITY_COMPACT_DOWNLINK;
    for (offer, support) in [(cap, 0), (0, cap), (cap, cap)] {
        let (mut client, mut server) = connected(ZSTD, offer, support);
        let payload = [2, 3, 1];
        let raw = [4, 2, 2, 3, 1];
        client.write(&payload).unwrap();
        assert_eq!(client.wire().as_slice(), raw);
        pump(&mut client, &mut server, 1).unwrap();
        assert_eq!(server.app().take(), payload);
        server.write(&payload).unwrap();
        server.write(&payload).unwrap();
        server.write(&[2, 3, 9]).unwrap();
        if offer & support == 0 {
            assert_eq!(&server.wire().as_slice()[..5], raw);
            assert_eq!(server.wire().len(), 15);
        } else {
            // Literal, repeat, then one changed byte in slot zero.
            assert_eq!(server.wire().as_slice(), [10, 2, 3, 1, 0, 4, 4, 9]);
        }
        pump(&mut server, &mut client, 1).unwrap();
        assert_eq!(client.app().take(), [2, 3, 1, 2, 3, 1, 2, 3, 9]);
    }
}

#[test]
fn compact_downlink_preserves_codec_history_and_never_expands_a_batch() {
    let cap = CAPABILITY_COMPACT_DOWNLINK;
    for codec in [ZSTD, CodecParams::Identity] {
        let (mut client, mut server) = connected(codec, cap, cap);
        let (_, mut baseline) = connected(codec, 0, 0);
        let mut seed = 17_u32;
        for len in [
            1, 4, 5, 16, 17, 24, 32, 33, 48, 49, 104, 105, 126, 127, 128, 16361, 16383, 65536,
        ] {
            let mut batch = vec![0; len];
            for byte in &mut batch {
                seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                *byte = seed.to_be_bytes()[0];
            }
            for i in [0, 0, 1, 2, 2] {
                batch[len - 1] = i;
                baseline.write(&batch).unwrap();
                server.write(&batch).unwrap();
                assert!(server.wire().len() <= baseline.wire().take().len());
                pump(&mut server, &mut client, if len <= 128 { 1 } else { 331 }).unwrap();
                assert_eq!(client.app().take(), batch);
            }
        }
        assert_eq!(client.stats().wire_bytes_in, server.stats().wire_bytes_out);
    }
}

#[test]
fn downlink_repeats_encoded_data_and_patches_only_when_smaller() {
    let cap = CAPABILITY_COMPACT_DOWNLINK;
    let (mut client, mut server) = connected(CodecParams::Identity, cap, cap);
    let mut body = [7_u8; 48];
    server.write(&body).unwrap();
    assert_eq!(server.wire().as_slice()[0], 23 + 48);
    pump(&mut server, &mut client, 1).unwrap();
    assert_eq!(client.app().take(), body);
    server.write(&body).unwrap();
    assert_eq!(server.wire().as_slice(), [3]);
    pump(&mut server, &mut client, 1).unwrap();
    assert_eq!(client.app().take(), body);
    body[47] = 8;
    server.write(&body).unwrap();
    assert_eq!(server.wire().as_slice(), [7, 0, 0, 0, 0, 0, 128, 8]);
    pump(&mut server, &mut client, 1).unwrap();
    assert_eq!(client.app().take(), body);
    // Six mask bytes and 42 replacements would tie a full literal.
    body[..42].fill(9);
    server.write(&body).unwrap();
    assert_eq!(server.wire().as_slice()[0], 23 + 48);
    pump(&mut server, &mut client, 1).unwrap();
    assert_eq!(client.app().take(), body);
}

#[test]
fn compact_downlink_interleaves_both_zstd_streams_and_raw_repeats() {
    let cap =
        CAPABILITY_COMPACT_DOWNLINK | CAPABILITY_ADAPTIVE_COMPRESSION | CAPABILITY_COMPACT_UPLINK;
    let (mut client, mut server) = connected(ZSTD, cap, cap);
    assert_eq!(client.capabilities(), cap);
    let terrain = vec![31; 8192];
    for _ in 0..8 {
        for (limited, data) in [
            (true, terrain.as_slice()),
            (false, &[1, 3]),
            (false, &[42; 96]),
        ] {
            server.set_bandwidth_limited(limited);
            server.write(data).unwrap();
            pump(&mut server, &mut client, 1).unwrap();
            assert_eq!(client.app().take(), data);
        }
        client.write(&[2, 6, 1]).unwrap();
        pump(&mut client, &mut server, 1).unwrap();
        assert_eq!(server.app().take(), [2, 6, 1]);
    }
}

#[test]
fn compact_downlink_rejects_invalid_references_and_bounds_inflation() {
    let cap = CAPABILITY_COMPACT_DOWNLINK;
    for bad in [
        &[0][..],
        &[6],
        &[7],
        &[10, 1, 2, 3, 4, 8],
        &[10, 1, 2, 3, 4, 0],
    ] {
        let (mut client, _) = connected(ZSTD, cap, cap);
        assert!(matches!(client.read(bad), Err(SessionError::Protocol(_))));
        assert!(matches!(client.read(&[]), Err(SessionError::Failed)));
    }
    let (mut client, _) = connected(ZSTD, cap, cap);
    let mut wire = Vec::new();
    crate::protocol::varint::put(&mut wire, (8 << 20) + 24);
    assert!(matches!(
        client.read(&wire),
        Err(SessionError::Protocol(ProtocolError::FrameTooLarge { .. }))
    ));
    let (mut client, _) = connected(CodecParams::Identity, cap, cap);
    client.read(&[23 + 48]).unwrap();
    client.read(&[1; 48]).unwrap();
    assert!(matches!(
        client.read(&vec![3; (16 << 20) / 48]),
        Err(SessionError::Codec(CodecError::OutputLimit { .. }))
    ));
}

fn data_body(session: &mut Session) -> &[u8] {
    let wire = session.wire().as_slice();
    let frame = frame::decode(wire, frame::DEFAULT_MAX_FRAME_LEN)
        .unwrap()
        .unwrap();
    assert_eq!(frame.kind, FrameKind::Data);
    assert_eq!(frame.consumed, wire.len());
    &wire[frame.body]
}

#[test]
fn adaptive_changes_real_bytes_and_preserves_order_and_history() {
    use crate::codec::Compressor;
    let cap = CAPABILITY_ADAPTIVE_COMPRESSION;
    let (mut client, mut server) = connected(ZSTD, cap, cap);
    assert_eq!(client.capabilities(), cap);
    assert_eq!(server.capabilities(), cap);
    // Synthetic eight-entry palette indices, not a terrain benchmark.
    let mut state = 12345_u32;
    let terrain: Vec<_> = (0..65536)
        .map(|_| {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            (state >> 29) as u8
        })
        .collect();
    let mut fixed3 = Compressor::new(ZSTD).unwrap();
    let mut fixed6 = Compressor::new(CodecParams::Zstd {
        level: 6,
        window_log: 20,
    })
    .unwrap();
    let warmup: Vec<_> = terrain.iter().map(|&index| index + 32).collect();
    let mut normal = Vec::new();
    let mut high = vec![adaptive::HIGH_STREAM];
    fixed3.compress(&warmup, &mut normal).unwrap();
    fixed6.compress(&terrain, &mut high).unwrap();
    server.write(&warmup).unwrap();
    assert_eq!(data_body(&mut server), normal);
    pump(&mut server, &mut client, 337).unwrap();

    let mut baseline = Compressor::new(ZSTD).unwrap();
    baseline.compress(&warmup, &mut Vec::new()).unwrap();
    let mut low = Vec::new();
    baseline.compress(&terrain, &mut low).unwrap();
    server.set_bandwidth_limited(true);
    server.write(&terrain).unwrap();
    assert_eq!(data_body(&mut server), high);
    println!(
        "{} input bytes: level 3 {}, level 6 including selector {}",
        terrain.len(),
        low.len(),
        high.len()
    );
    assert!(high.len() < low.len());
    pump(&mut server, &mut client, 337).unwrap();
    // No new hint: immediately resume the original history, not a cold level 3.
    let first_len = normal.len();
    normal.clear();
    fixed3.compress(&warmup, &mut normal).unwrap();
    server.write(&warmup).unwrap();
    assert_eq!(data_body(&mut server), normal);
    assert!(normal.len() < first_len / 4);
    pump(&mut server, &mut client, 3).unwrap();
    assert_eq!(
        client.app().take(),
        [&warmup[..], &terrain, &warmup].concat()
    );
    assert_eq!(client.stats().wire_bytes_in, server.stats().wire_bytes_out);

    // Replay the next level-6 block independently of the sender's wall-clock
    // cooldown. The receiver must retain that history across the level-3 write.
    high.truncate(1);
    fixed6.compress(&terrain, &mut high).unwrap();
    assert!(high.len() < low.len() / 4);
    let mut wire = Vec::new();
    frame::put_header(&mut wire, FrameKind::Data, high.len());
    wire.extend_from_slice(&high);
    client.read(&wire).unwrap();
    assert_eq!(client.app().take(), terrain);
}

#[test]
fn hints_require_both_peers_and_server_level_three() {
    let cap = CAPABILITY_ADAPTIVE_COMPRESSION;
    for (codec, offer, support) in [
        (ZSTD, cap, 0),
        (ZSTD, 0, cap),
        (ZSTD, 0, 0),
        (CodecParams::Identity, cap, cap),
        (
            CodecParams::Zstd {
                level: 0,
                window_log: 20,
            },
            cap,
            cap,
        ),
        (
            CodecParams::Zstd {
                level: 6,
                window_log: 20,
            },
            cap,
            cap,
        ),
    ] {
        let (mut client, mut server) = connected(codec, offer | 1, support | 1);
        assert_eq!(client.capabilities(), 1);
        assert_eq!(server.capabilities(), 1);
        let mut expected = Vec::new();
        let input = [adaptive::HIGH_STREAM; 8192];
        crate::codec::Compressor::new(codec)
            .unwrap()
            .compress(&input, &mut expected)
            .unwrap();
        server.set_bandwidth_limited(true);
        server.write(&input).unwrap();
        assert_eq!(data_body(&mut server), expected);
        pump(&mut server, &mut client, 100).unwrap();
        assert_eq!(client.app().take(), input);
    }
}

#[test]
fn raw_cancelled_and_client_writes_do_not_switch() {
    let cap = CAPABILITY_ADAPTIVE_COMPRESSION;
    let (mut client, mut server) = connected(ZSTD, cap, cap);
    for sender in [&mut client, &mut server] {
        sender.set_bandwidth_limited(true);
        sender.write(b"raw").unwrap();
        assert_eq!(sender.wire().take(), b"\x04\x02raw");
        for hint in [None, Some(false), Some(true)] {
            if let Some(limited) = hint {
                sender.set_bandwidth_limited(true);
                sender.set_bandwidth_limited(limited);
            }
            sender.write(&[42; 4096]).unwrap();
            let expected = hint == Some(true) && sender.role() == Role::Server;
            assert_eq!(data_body(sender)[0] == adaptive::HIGH_STREAM, expected);
            sender.wire().take();
        }
    }
}

#[test]
fn high_stream_rejects_empty_and_oversized_batches() {
    let cap = CAPABILITY_ADAPTIVE_COMPRESSION;
    let (mut client, _) = connected(ZSTD, cap, cap);
    assert!(matches!(
        client.read(&[2, 1, adaptive::HIGH_STREAM]),
        Err(SessionError::Protocol(_))
    ));
    let (mut client, _) = connected(ZSTD, cap, cap);
    let mut body = vec![adaptive::HIGH_STREAM];
    crate::codec::Compressor::new(ZSTD)
        .unwrap()
        .compress(&vec![0; adaptive::MAX_HIGH_LEN + 1], &mut body)
        .unwrap();
    let mut wire = Vec::new();
    frame::put_header(&mut wire, FrameKind::Data, body.len());
    wire.extend_from_slice(&body);
    assert!(matches!(
        client.read(&wire),
        Err(SessionError::Codec(CodecError::OutputLimit { .. }))
    ));
}

#[test]
fn streaming_reads_still_bound_undrained_output() {
    let (mut client, mut server) = connected(ZSTD, 0, 0);
    client.write(&vec![1; MAX_BATCH_LEN]).unwrap();
    server.read_chunk(&client.wire().take()).unwrap();
    client.write(&vec![2; 4 * MAX_BATCH_LEN]).unwrap();
    assert!(matches!(
        server.read_chunk(&client.wire().take()),
        Err(SessionError::Codec(CodecError::OutputLimit { .. }))
    ));
}

#[test]
fn streaming_reads_yield_between_frames_without_losing_history_or_counting_twice() {
    for capabilities in [0, CAPABILITY_COMPACT_DOWNLINK | CAPABILITY_COMPACT_UPLINK] {
        let settings = SessionConfig {
            capabilities,
            ..config(ZSTD)
        };
        let mut client = Session::new(Role::Client, settings).unwrap();
        let mut server = Session::new(Role::Server, settings).unwrap();
        // Include the hello, then split a compressed body across the yield path.
        stream_burst(&mut client, &mut server, 0);
        stream_burst(&mut server, &mut client, 18);
        stream_burst(&mut client, &mut server, 5);
    }
}

fn stream_burst(sender: &mut Session, receiver: &mut Session, split: usize) {
    for tag in 0..6 {
        sender.write(&vec![tag; MAX_BATCH_LEN]).unwrap();
    }
    sender.write(b"tail").unwrap();
    let wire = sender.wire().take();
    assert_eq!(receiver.read_chunk(&wire[..split]).unwrap(), split);
    let mut rest = &wire[split..];
    let mut blocks = 0;
    while !rest.is_empty() {
        let n = receiver.read_chunk(rest).unwrap();
        assert!(n > 0);
        rest = &rest[n..];
        let out = receiver.app().take();
        assert!(out.len() <= 16 << 20);
        let mut chunks = out.chunks_exact(MAX_BATCH_LEN);
        for chunk in &mut chunks {
            assert!(chunk.iter().all(|&b| b == blocks));
            blocks += 1;
        }
        if rest.is_empty() {
            assert_eq!(chunks.remainder(), b"tail");
        } else {
            assert!(chunks.remainder().is_empty());
        }
    }
    assert_eq!(blocks, 6);
    assert_eq!(
        receiver.stats().wire_bytes_in,
        sender.stats().wire_bytes_out
    );
    assert_eq!(receiver.stats().app_bytes_in, sender.stats().app_bytes_out);
}
