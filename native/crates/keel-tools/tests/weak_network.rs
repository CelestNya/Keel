//! QUIC and TCP through the weak-network simulator.
//!
//! These tests guard the transport's behaviour under loss, delay, bandwidth limits and
//! outages, and double as end-to-end tests of the simulator itself.

// Test helpers outside #[test] functions; byte patterns intentionally wrap.
#![allow(clippy::unwrap_used, clippy::cast_possible_truncation)]

use std::net::{Ipv4Addr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use bytes::Bytes;
use keel_core::quic::{
    self, AcceptHandler, CloseReason, Congestion, ConnectionEvents, QuicConnection, QuicServer,
    TransportSettings,
};
use keel_tools::netsim::{LinkConfig, Netsim, NetsimConfig};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::runtime::Handle;
use tokio::sync::mpsc;

const DEADLINE: Duration = Duration::from_secs(30);

fn localhost() -> SocketAddr {
    SocketAddr::new(Ipv4Addr::LOCALHOST.into(), 0)
}

fn payload(len: usize) -> Vec<u8> {
    (0..len).map(|i| (i * 31 % 251) as u8).collect()
}

#[derive(Debug)]
enum Event {
    Connected,
    Data(Vec<u8>),
    Closed(#[allow(dead_code)] CloseReason),
}

struct Events(mpsc::UnboundedSender<Event>);

impl ConnectionEvents for Events {
    fn on_connected(&self) {
        let _ = self.0.send(Event::Connected);
    }

    fn on_data(&self, data: &[u8]) {
        let _ = self.0.send(Event::Data(data.to_vec()));
    }

    fn on_closed(&self, reason: &CloseReason) {
        let _ = self.0.send(Event::Closed(reason.clone()));
    }
}

struct Echo(Arc<QuicConnection>);

impl ConnectionEvents for Echo {
    fn on_data(&self, data: &[u8]) {
        let _ = self.0.send(Bytes::copy_from_slice(data));
    }

    fn on_closed(&self, _reason: &CloseReason) {}
}

#[derive(Default)]
struct EchoServer(Mutex<Vec<Arc<QuicConnection>>>);

impl AcceptHandler for EchoServer {
    fn on_accept(&self, connection: Arc<QuicConnection>) -> Option<Arc<dyn ConnectionEvents>> {
        self.0.lock().unwrap().push(connection.clone());
        Some(Arc::new(Echo(connection)))
    }
}

/// A QUIC echo server behind a simulator, and a client connected through it.
struct QuicSetup {
    netsim: Netsim,
    client: Arc<QuicConnection>,
    events: mpsc::UnboundedReceiver<Event>,
    server: QuicServer,
    peers: Arc<EchoServer>,
}

async fn quic_through(up: LinkConfig, down: LinkConfig) -> QuicSetup {
    quic_with(up, down, TransportSettings::default(), 0x5eed).await
}

async fn quic_with(
    up: LinkConfig,
    down: LinkConfig,
    settings: TransportSettings,
    seed: u64,
) -> QuicSetup {
    let peers = Arc::new(EchoServer::default());
    let server =
        QuicServer::bind(&Handle::current(), localhost(), &settings, peers.clone()).unwrap();
    let (netsim, client, events) = open_path(&server, up, down, &settings, seed).await;
    QuicSetup {
        netsim,
        client,
        events,
        server,
        peers,
    }
}

async fn open_path(
    server: &QuicServer,
    up: LinkConfig,
    down: LinkConfig,
    settings: &TransportSettings,
    seed: u64,
) -> (Netsim, Arc<QuicConnection>, mpsc::UnboundedReceiver<Event>) {
    let mut config = NetsimConfig::new(localhost(), server.local_addr());
    config.seed = seed;
    config.up = up;
    config.down = down;
    config.tcp = false;
    let netsim = Netsim::start(config).await.unwrap();
    let (tx, mut events) = mpsc::unbounded_channel();
    let client = quic::connect(
        &Handle::current(),
        netsim.local_addr(),
        quic::FALLBACK_SERVER_NAME,
        settings,
        Duration::from_secs(10),
        Arc::new(Events(tx)),
    )
    .unwrap();
    // Warm up both directions before simulating a path interruption.
    client.send(Bytes::from_static(b"!")).unwrap();
    assert!(matches!(next(&mut events).await, Event::Connected));
    let echoed = receive(&mut events, 1).await;
    assert_eq!(echoed, b"!");
    (netsim, client, events)
}

async fn next(events: &mut mpsc::UnboundedReceiver<Event>) -> Event {
    tokio::time::timeout(DEADLINE, events.recv())
        .await
        .expect("timed out waiting for a transport event")
        .expect("event channel closed")
}

async fn receive(events: &mut mpsc::UnboundedReceiver<Event>, len: usize) -> Vec<u8> {
    let mut received = Vec::with_capacity(len);
    while received.len() < len {
        match next(events).await {
            Event::Data(data) => received.extend_from_slice(&data),
            other => panic!("unexpected event {other:?} after {} bytes", received.len()),
        }
    }
    received
}

fn send_chunked(client: &QuicConnection, data: &[u8]) {
    for chunk in data.chunks(16 * 1024) {
        client.send(Bytes::copy_from_slice(chunk)).unwrap();
    }
}

fn link(delay_ms: u64, loss: f64) -> LinkConfig {
    LinkConfig {
        delay: Duration::from_millis(delay_ms),
        jitter: Duration::from_millis(delay_ms / 5),
        loss,
        ..LinkConfig::default()
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn quic_delivers_intact_data_under_loss_and_delay() {
    let mut setup = quic_through(link(25, 0.05), link(25, 0.05)).await;
    let data = payload(256 * 1024);
    let started = Instant::now();
    send_chunked(&setup.client, &data);
    assert_eq!(receive(&mut setup.events, data.len()).await, data);
    let elapsed = started.elapsed();

    let stats = setup.client.stats().unwrap();
    let (up, down) = setup.netsim.stats();
    eprintln!("256 KiB echo in {elapsed:?}; {stats:?}; up {up:?}; down {down:?}");
    assert!(
        up.lost > 0 && down.lost > 0,
        "the simulator dropped packets"
    );
    assert!(stats.lost_packets > 0, "QUIC detected the loss");
    assert!(stats.min_rtt >= Duration::from_millis(45), "{stats:?}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn quic_survives_a_short_blackout() {
    let mut setup = quic_through(link(10, 0.0), link(10, 0.0)).await;
    setup.netsim.set_blackout(true);
    let data = payload(64 * 1024);
    send_chunked(&setup.client, &data);
    tokio::time::sleep(Duration::from_secs(3)).await;
    assert!(
        setup.events.try_recv().is_err(),
        "nothing passes a blackout"
    );
    setup.netsim.set_blackout(false);

    let started = Instant::now();
    assert_eq!(receive(&mut setup.events, data.len()).await, data);
    eprintln!("recovered {:?} after the blackout", started.elapsed());
    let (up, _) = setup.netsim.stats();
    assert!(up.blackout_dropped > 0);
    assert!(!setup.client.is_closed());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn quic_throughput_follows_the_bottleneck() {
    let narrow = LinkConfig {
        bandwidth: Some(500_000),
        queue: 64 * 1024,
        ..link(10, 0.0)
    };
    let mut setup = quic_through(link(10, 0.0), narrow).await;
    let data = payload(384 * 1024);
    let started = Instant::now();
    send_chunked(&setup.client, &data);
    assert_eq!(receive(&mut setup.events, data.len()).await, data);
    let elapsed = started.elapsed();
    eprintln!("{} KiB through 500 kB/s in {elapsed:?}", data.len() / 1024);
    // At least the serialization time of the echoed data at 500 kB/s.
    assert!(elapsed >= Duration::from_millis(750), "{elapsed:?}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn tcp_is_delayed_paced_and_intact() {
    let echo = TcpListener::bind(localhost()).await.unwrap();
    let upstream = echo.local_addr().unwrap();
    tokio::spawn(async move {
        let (mut stream, _) = echo.accept().await.unwrap();
        let (mut read, mut write) = stream.split();
        tokio::io::copy(&mut read, &mut write).await.unwrap();
    });
    let mut config = NetsimConfig::new(localhost(), upstream);
    config.up = link(30, 0.0);
    config.down = LinkConfig {
        bandwidth: Some(1_000_000),
        ..link(30, 0.0)
    };
    config.udp = false;
    let netsim = Netsim::start(config).await.unwrap();
    let mut stream = TcpStream::connect(netsim.local_addr()).await.unwrap();

    let started = Instant::now();
    stream.write_all(b"x").await.unwrap();
    let mut byte = [0];
    stream.read_exact(&mut byte).await.unwrap();
    let rtt = started.elapsed();
    assert!(rtt >= Duration::from_millis(60), "rtt {rtt:?}");

    let data = payload(256 * 1024);
    let started = Instant::now();
    let (mut read, mut write) = stream.into_split();
    let writer = {
        let data = data.clone();
        tokio::spawn(async move { write.write_all(&data).await.unwrap() })
    };
    let mut received = vec![0; data.len()];
    tokio::time::timeout(DEADLINE, read.read_exact(&mut received))
        .await
        .unwrap()
        .unwrap();
    writer.await.unwrap();
    assert_eq!(received, data);
    let elapsed = started.elapsed();
    assert!(
        elapsed >= Duration::from_millis(250),
        "{elapsed:?} at 1 MB/s"
    );
}

/// Manual comparison, since elapsed time depends on host scheduling.
#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "run explicitly with --ignored --nocapture"]
async fn compare_congestion() {
    let data = payload(256 * 1024);
    for (jitter, loss) in [(0, 0.0), (5, 0.0), (5, 0.01), (5, 0.05)] {
        for seed in [100, 101, 102] {
            for congestion in [Congestion::Cubic, Congestion::Bbr] {
                let settings = TransportSettings {
                    congestion,
                    ..TransportSettings::default()
                };
                let path = LinkConfig {
                    jitter: Duration::from_millis(jitter),
                    bandwidth: Some(2_000_000),
                    queue: 64 * 1024,
                    ..link(25, loss)
                };
                let mut setup = quic_with(path, path, settings, seed).await;
                let started = Instant::now();
                send_chunked(&setup.client, &data);
                assert_eq!(receive(&mut setup.events, data.len()).await, data);
                let elapsed = started.elapsed().as_millis();
                let stats = setup.client.stats().unwrap();
                eprintln!(
                    "{congestion:?} jitter={jitter} loss={loss} seed={seed} ms={elapsed} tx={} sent={} lost={} rtt_ms={}",
                    stats.udp_tx_bytes,
                    stats.sent_packets,
                    stats.lost_packets,
                    stats.rtt.as_millis()
                );
                setup.client.close(0, "done");
            }
        }
    }
}

async fn resumable(grace: Duration) -> QuicSetup {
    let settings = TransportSettings {
        idle_timeout: Duration::from_secs(1),
        keep_alive_interval: Duration::from_millis(200),
        resume_grace: grace,
        ..TransportSettings::default()
    };
    quic_with(link(5, 0.0), link(5, 0.0), settings, 77).await
}

async fn interrupt(setup: &QuicSetup) {
    setup.netsim.set_blackout(true);
    tokio::time::timeout(Duration::from_secs(5), async {
        while !setup.client.stats().unwrap().recovering {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    })
    .await
    .expect("physical connection did not time out");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn resumes_after_transport_loss_without_gaps_or_duplicates() {
    let mut setup = resumable(Duration::from_secs(7)).await;
    for generation in 1..=2 {
        let before = setup.client.stats().unwrap();
        let mut data = payload(1536 * 1024);
        // Lose a write larger than the send window, then queue another
        // while suspended. The first write is only partially accepted.
        setup.netsim.set_blackout(true);
        setup.client.send(Bytes::copy_from_slice(&data)).unwrap();
        interrupt(&setup).await;
        assert!(setup.events.try_recv().is_err());
        setup.client.send(Bytes::from_static(b"tail")).unwrap();
        data.extend_from_slice(b"tail");
        setup.netsim.set_blackout(false);
        assert_eq!(receive(&mut setup.events, data.len()).await, data);
        let peers = setup.peers.0.lock().unwrap();
        assert_eq!(
            peers.len(),
            1,
            "resumption must not call the acceptor twice"
        );
        assert_eq!(peers[0].stats().unwrap().resumptions, generation);
        let after = setup.client.stats().unwrap();
        assert!(!after.recovering);
        assert_eq!(after.resumptions, generation);
        assert!(after.udp_tx_bytes > before.udp_tx_bytes);
        assert!(after.udp_datagrams > before.udp_datagrams);
    }
    setup.client.close(0, "done");
    assert!(matches!(
        next(&mut setup.events).await,
        Event::Closed(CloseReason::Local)
    ));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn grace_expires_once_and_rejects_late_writes() {
    let mut setup = resumable(Duration::from_millis(500)).await;
    interrupt(&setup).await;
    assert!(matches!(
        next(&mut setup.events).await,
        Event::Closed(CloseReason::TimedOut)
    ));
    assert!(setup.client.send(Bytes::from_static(b"late")).is_err());
    assert!(setup.events.try_recv().is_err());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn leaving_during_recovery_cancels_retries() {
    let mut setup = resumable(Duration::from_secs(10)).await;
    interrupt(&setup).await;
    setup.client.close(0, "leave");
    let closed = tokio::time::timeout(Duration::from_secs(1), next(&mut setup.events))
        .await
        .unwrap();
    assert!(matches!(closed, Event::Closed(CloseReason::Local)));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn listener_shutdown_evicts_suspended_sessions() {
    let setup = resumable(Duration::from_secs(10)).await;
    let peer = setup.peers.0.lock().unwrap()[0].clone();
    interrupt(&setup).await;
    tokio::time::timeout(Duration::from_secs(4), async {
        while !peer.stats().unwrap().recovering {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        setup.server.close();
        while !peer.is_closed() {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    })
    .await
    .expect("server waited for the grace period during shutdown");
    setup.client.close(0, "done");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn concurrent_resumptions_keep_sessions_isolated() {
    let settings = TransportSettings {
        idle_timeout: Duration::from_secs(1),
        keep_alive_interval: Duration::from_millis(200),
        resume_grace: Duration::from_secs(10),
        ..TransportSettings::default()
    };
    let peers = Arc::new(EchoServer::default());
    let server =
        QuicServer::bind(&Handle::current(), localhost(), &settings, peers.clone()).unwrap();
    let mut paths = Vec::new();
    for seed in 0..12 {
        paths.push(open_path(&server, link(2, 0.0), link(2, 0.0), &settings, seed).await);
    }
    for (sim, _, _) in &paths {
        sim.set_blackout(true);
    }
    tokio::time::timeout(Duration::from_secs(5), async {
        while paths
            .iter()
            .any(|(_, client, _)| !client.stats().unwrap().recovering)
        {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    })
    .await
    .expect("not all clients entered recovery");
    for (id, (sim, client, _)) in paths.iter().enumerate() {
        client.send(Bytes::from(vec![id as u8; 96 * 1024])).unwrap();
        sim.set_blackout(false);
    }
    for (id, (_, client, events)) in paths.iter_mut().enumerate() {
        assert_eq!(receive(events, 96 * 1024).await, vec![id as u8; 96 * 1024]);
        assert_eq!(client.stats().unwrap().resumptions, 1);
    }
    let accepted = peers.0.lock().unwrap();
    assert_eq!(accepted.len(), paths.len());
    assert!(
        accepted
            .iter()
            .all(|peer| peer.stats().unwrap().resumptions == 1)
    );
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn zero_grace_closes_on_physical_timeout() {
    let mut setup = resumable(Duration::ZERO).await;
    setup.netsim.set_blackout(true);
    assert!(matches!(
        next(&mut setup.events).await,
        Event::Closed(CloseReason::TimedOut)
    ));
}
