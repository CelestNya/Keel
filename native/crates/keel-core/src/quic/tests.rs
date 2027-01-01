use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV6};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bytes::Bytes;
use tokio::sync::mpsc;

use super::*;

/// Forwards transport events into a channel so tests can await them.
#[derive(Debug)]
enum Event {
    Connected,
    Data(Vec<u8>),
    Closed(CloseReason),
}

#[derive(Debug)]
struct ChannelEvents(mpsc::UnboundedSender<Event>);

impl ConnectionEvents for ChannelEvents {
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

/// Echoes every byte back to the client.
#[derive(Debug, Default)]
struct EchoHandler {
    connections: Mutex<Vec<Arc<QuicConnection>>>,
}

#[derive(Debug)]
struct Echo(Arc<QuicConnection>);

impl ConnectionEvents for Echo {
    fn on_data(&self, data: &[u8]) {
        let _ = self.0.send(Bytes::copy_from_slice(data));
    }

    fn on_closed(&self, _reason: &CloseReason) {}
}

impl AcceptHandler for EchoHandler {
    fn on_accept(&self, connection: Arc<QuicConnection>) -> Option<Arc<dyn ConnectionEvents>> {
        self.connections.lock().unwrap().push(connection.clone());
        Some(Arc::new(Echo(connection)))
    }
}

struct Refuse;

impl AcceptHandler for Refuse {
    fn on_accept(&self, _connection: Arc<QuicConnection>) -> Option<Arc<dyn ConnectionEvents>> {
        None
    }
}

fn localhost() -> SocketAddr {
    SocketAddr::new(Ipv4Addr::LOCALHOST.into(), 0)
}

async fn next(rx: &mut mpsc::UnboundedReceiver<Event>) -> Event {
    tokio::time::timeout(Duration::from_secs(10), rx.recv())
        .await
        .expect("timed out waiting for event")
        .expect("event channel closed")
}

fn connect_client(server: &QuicServer) -> (Arc<QuicConnection>, mpsc::UnboundedReceiver<Event>) {
    let (tx, rx) = mpsc::unbounded_channel();
    let addr = SocketAddr::new(Ipv4Addr::LOCALHOST.into(), server.local_addr().port());
    let connection = connect(
        &tokio::runtime::Handle::current(),
        addr,
        FALLBACK_SERVER_NAME,
        &TransportSettings::default(),
        Duration::from_secs(5),
        Arc::new(ChannelEvents(tx)),
    )
    .unwrap();
    (connection, rx)
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn echoes_large_payload_in_order() {
    let handler = Arc::new(EchoHandler::default());
    let server = QuicServer::bind(
        &tokio::runtime::Handle::current(),
        localhost(),
        &TransportSettings::default(),
        handler.clone(),
    )
    .unwrap();

    let (client, mut rx) = connect_client(&server);
    // Written before the handshake completes: must be buffered, not lost.
    let payload: Vec<u8> = (0..2_000_000u32).map(|i| (i % 253) as u8).collect();
    for chunk in payload.chunks(10_000) {
        client.send(Bytes::copy_from_slice(chunk)).unwrap();
    }

    assert!(matches!(next(&mut rx).await, Event::Connected));
    let mut received = Vec::new();
    while received.len() < payload.len() {
        match next(&mut rx).await {
            Event::Data(data) => received.extend(data),
            other => panic!("unexpected event {other:?}"),
        }
    }
    assert_eq!(received, payload);
    assert!(client.stats().unwrap().rtt < Duration::from_secs(1));
    assert_eq!(handler.connections.lock().unwrap().len(), 1);

    client.close(0, "done");
    assert!(matches!(
        next(&mut rx).await,
        Event::Closed(CloseReason::Local)
    ));
    assert!(client.is_closed());
    assert!(matches!(
        client.send(Bytes::from_static(b"late")),
        Err(QuicError::Closed)
    ));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn client_observes_server_shutdown() {
    let server = QuicServer::bind(
        &tokio::runtime::Handle::current(),
        localhost(),
        &TransportSettings::default(),
        Arc::new(EchoHandler::default()),
    )
    .unwrap();
    let (client, mut rx) = connect_client(&server);
    client.send(Bytes::from_static(b"ping")).unwrap();
    assert!(matches!(next(&mut rx).await, Event::Connected));
    assert!(matches!(next(&mut rx).await, Event::Data(_)));

    server.close();
    match next(&mut rx).await {
        Event::Closed(CloseReason::PeerClosed { code, reason }) => {
            assert_eq!(code, 0);
            assert_eq!(reason, "server closed")
        }
        other => panic!("unexpected event {other:?}"),
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn refused_connections_are_reported() {
    let server = QuicServer::bind(
        &tokio::runtime::Handle::current(),
        localhost(),
        &TransportSettings::default(),
        Arc::new(Refuse),
    )
    .unwrap();
    let (client, mut rx) = connect_client(&server);
    client.send(Bytes::from_static(b"hello")).unwrap();
    assert!(matches!(next(&mut rx).await, Event::Connected));
    match next(&mut rx).await {
        Event::Closed(CloseReason::PeerClosed { code, .. }) => assert_eq!(code, 1),
        other => panic!("unexpected event {other:?}"),
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn connect_times_out_without_server() {
    // Bind and drop a socket to obtain a port with nobody listening.
    let port = std::net::UdpSocket::bind(localhost())
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let (tx, mut rx) = mpsc::unbounded_channel();
    let _connection = connect(
        &tokio::runtime::Handle::current(),
        SocketAddr::new(Ipv4Addr::LOCALHOST.into(), port),
        FALLBACK_SERVER_NAME,
        &TransportSettings::default(),
        Duration::from_millis(300),
        Arc::new(ChannelEvents(tx)),
    )
    .unwrap();
    assert!(matches!(
        next(&mut rx).await,
        Event::Closed(CloseReason::ConnectFailed(_))
    ));
}

#[test]
fn connect_works_outside_the_runtime_context() {
    // Mirrors the JNI layer, which calls `connect` from a plain Java thread.
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let (tx, mut rx) = mpsc::unbounded_channel();
    let connection = connect(
        runtime.handle(),
        SocketAddr::new(Ipv4Addr::LOCALHOST.into(), 9),
        FALLBACK_SERVER_NAME,
        &TransportSettings::default(),
        Duration::from_secs(30),
        Arc::new(ChannelEvents(tx)),
    )
    .unwrap();
    connection.close(0, "abort");
    let event = runtime.block_on(next(&mut rx));
    assert!(matches!(event, Event::Closed(CloseReason::Local)));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn close_while_connecting_is_immediate() {
    let port = std::net::UdpSocket::bind(localhost())
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let (tx, mut rx) = mpsc::unbounded_channel();
    let connection = connect(
        &tokio::runtime::Handle::current(),
        SocketAddr::new(Ipv4Addr::LOCALHOST.into(), port),
        FALLBACK_SERVER_NAME,
        &TransportSettings::default(),
        Duration::from_secs(30),
        Arc::new(ChannelEvents(tx)),
    )
    .unwrap();
    connection.close(0, "abort");
    assert!(matches!(
        next(&mut rx).await,
        Event::Closed(CloseReason::Local)
    ));
}

#[test]
fn queued_writes_have_a_byte_limit() {
    let (handle, mut queue) = QuicConnection::new(localhost());
    let chunk = Bytes::from(vec![0; 1 << 20]);
    assert!(!handle.send_with_pressure(Bytes::from_static(b"x")).unwrap());
    drop(queue.try_recv().unwrap());
    assert!(handle.send_with_pressure(chunk.clone()).unwrap());
    for _ in 1..16 {
        handle.send(chunk.clone()).unwrap();
    }
    assert!(matches!(
        handle.send(chunk.clone()),
        Err(QuicError::QueueFull)
    ));
    drop(queue.try_recv().unwrap());
    handle.send(chunk).unwrap();
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn route_changes_rebind_without_reopening_the_stream() {
    let handler = Arc::new(EchoHandler::default());
    let runtime = tokio::runtime::Handle::current();
    let settings = TransportSettings::default();
    let server = QuicServer::bind(&runtime, localhost(), &settings, handler.clone()).unwrap();
    let (tx, mut rx) = mpsc::unbounded_channel();
    // Simulate OS route observations only. Socket replacement and QUIC path
    // validation use a real server and fresh loopback UDP ports.
    let (routes, current) = tokio::sync::watch::channel(Some(Ipv4Addr::LOCALHOST.into()));
    let (sampled, mut samples) = mpsc::unbounded_channel();
    let client = client::connect_with_route(
        &runtime,
        server.local_addr(),
        FALLBACK_SERVER_NAME,
        &settings,
        Duration::from_secs(5),
        Arc::new(ChannelEvents(tx)),
        move || {
            let source = *current.borrow();
            let _ = sampled.send(source);
            source
        },
    )
    .unwrap();
    client.send(Bytes::from_static(b"before")).unwrap();
    assert!(matches!(next(&mut rx).await, Event::Connected));
    assert!(matches!(next(&mut rx).await, Event::Data(d) if d == b"before"));
    let peer = handler.connections.lock().unwrap()[0].clone();
    let mut addr = peer.remote_address();
    for route in [
        Some(Ipv4Addr::new(127, 0, 0, 2).into()),
        None,
        Some(Ipv4Addr::new(127, 0, 0, 2).into()),
    ] {
        routes.send(route).unwrap();
        if route.is_none() {
            tokio::time::timeout(Duration::from_secs(5), async {
                while samples.recv().await.unwrap().is_some() {}
            })
            .await
            .unwrap();
            assert_eq!(peer.remote_address(), addr);
            continue;
        }
        tokio::time::timeout(Duration::from_secs(5), async {
            while peer.remote_address() == addr {
                tokio::time::sleep(Duration::from_millis(20)).await;
            }
        })
        .await
        .unwrap();
        addr = peer.remote_address();
        client.send(Bytes::from_static(b"after")).unwrap();
        assert!(matches!(next(&mut rx).await, Event::Data(d) if d == b"after"));
    }
    assert_eq!(handler.connections.lock().unwrap().len(), 1);
    client.close(0, "done");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn unspecified_ipv6_bind_accepts_ipv4_loopback() {
    let server = QuicServer::bind(
        &tokio::runtime::Handle::current(),
        SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 0, 0, 0)),
        &TransportSettings::default(),
        Arc::new(EchoHandler::default()),
    )
    .unwrap();
    let (client, mut rx) = connect_client(&server);
    client.send(Bytes::from_static(b"hello")).unwrap();
    assert!(matches!(next(&mut rx).await, Event::Connected));
    assert!(matches!(next(&mut rx).await, Event::Data(d) if d == b"hello"));
    client.close(0, "done");
}
