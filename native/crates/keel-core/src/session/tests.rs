use super::*;
use crate::codec::CodecParams;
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
    use crate::protocol::frame::{self, FrameKind, RAW_LIMIT};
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
