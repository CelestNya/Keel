//! A weak-network simulator for UDP (QUIC) and TCP.
//!
//! [`Netsim`] listens on one port for both protocols, like a Keel server, and
//! forwards everything to an upstream address. Each direction passes through a
//! [`LinkConfig`]:
//!
//! * **bandwidth** — packets are serialized at the configured rate behind a FIFO queue;
//!   UDP packets that would exceed the queue are dropped (tail drop), TCP reads are
//!   paced instead;
//! * **delay** and **jitter** — a fixed one-way delay plus a uniformly distributed extra
//!   delay. UDP packets may be reordered by jitter, TCP data never is;
//! * **loss** — random UDP packet loss. TCP cannot lose data in userspace; its loss
//!   shows up as delay in a real network and is approximated with jitter;
//! * **blackout** — a full outage toggled at runtime: UDP packets are dropped, TCP data
//!   is held until the outage ends.
//!
//! The simulator is meant for loopback tests and manual experiments, not for exact
//! emulation: timers have roughly millisecond resolution.

use std::collections::HashMap;
use std::io;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bytes::Bytes;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{mpsc, watch};
use tokio::time::{Instant, sleep, sleep_until};

/// How long an idle UDP flow keeps its upstream socket.
const UDP_FLOW_IDLE: Duration = Duration::from_secs(120);

/// Largest datagram the proxy forwards.
const MAX_DATAGRAM: usize = 65_535;

/// Read size of the TCP pumps.
const TCP_CHUNK: usize = 16 * 1024;

/// Behaviour of one direction of the simulated link.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LinkConfig {
    /// Fixed one-way delay.
    pub delay: Duration,
    /// Upper bound of an additional, uniformly distributed delay.
    pub jitter: Duration,
    /// Probability that a UDP packet is dropped, between 0 and 1.
    pub loss: f64,
    /// Bottleneck rate in bytes per second, or `None` for unlimited.
    pub bandwidth: Option<u64>,
    /// Bytes that may wait for the bottleneck before UDP packets are dropped.
    pub queue: u64,
}

impl Default for LinkConfig {
    fn default() -> Self {
        Self {
            delay: Duration::ZERO,
            jitter: Duration::ZERO,
            loss: 0.0,
            bandwidth: None,
            queue: 256 * 1024,
        }
    }
}

/// Settings of a [`Netsim`] instance.
#[derive(Debug, Clone, PartialEq)]
pub struct NetsimConfig {
    /// Address to listen on; port 0 picks a free port shared by UDP and TCP.
    pub listen: SocketAddr,
    /// Address everything is forwarded to.
    pub upstream: SocketAddr,
    /// Client to upstream direction.
    pub up: LinkConfig,
    /// Upstream to client direction.
    pub down: LinkConfig,
    /// All UDP replies compete for a single server egress queue and rate.
    pub shared_downlink: bool,
    /// Seed of the random number generator, for reproducible runs.
    pub seed: u64,
    /// Whether to proxy UDP.
    pub udp: bool,
    /// Whether to proxy TCP.
    pub tcp: bool,
}

impl NetsimConfig {
    /// A transparent proxy from `listen` to `upstream`.
    #[must_use]
    pub fn new(listen: SocketAddr, upstream: SocketAddr) -> Self {
        Self {
            listen,
            upstream,
            up: LinkConfig::default(),
            down: LinkConfig::default(),
            shared_downlink: false,
            seed: 0x5EED,
            udp: true,
            tcp: true,
        }
    }
}

/// Counters of one direction.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct DirectionStats {
    /// UDP payload bytes received before shaping, including drops and retransmissions.
    pub udp_input_bytes: u64,
    /// UDP packets or TCP chunks forwarded.
    pub forwarded: u64,
    /// Bytes forwarded.
    pub forwarded_bytes: u64,
    /// UDP packets dropped by random loss.
    pub lost: u64,
    /// UDP packets dropped because the bottleneck queue was full.
    pub queue_dropped: u64,
    /// UDP packets dropped during a blackout.
    pub blackout_dropped: u64,
}

#[derive(Debug, Default)]
struct Counters {
    udp_input_bytes: AtomicU64,
    forwarded: AtomicU64,
    forwarded_bytes: AtomicU64,
    lost: AtomicU64,
    queue_dropped: AtomicU64,
    blackout_dropped: AtomicU64,
}

impl Counters {
    fn snapshot(&self) -> DirectionStats {
        DirectionStats {
            udp_input_bytes: self.udp_input_bytes.load(Ordering::Relaxed),
            forwarded: self.forwarded.load(Ordering::Relaxed),
            forwarded_bytes: self.forwarded_bytes.load(Ordering::Relaxed),
            lost: self.lost.load(Ordering::Relaxed),
            queue_dropped: self.queue_dropped.load(Ordering::Relaxed),
            blackout_dropped: self.blackout_dropped.load(Ordering::Relaxed),
        }
    }

    fn forwarded(&self, len: usize) {
        self.forwarded.fetch_add(1, Ordering::Relaxed);
        self.forwarded_bytes
            .fetch_add(len as u64, Ordering::Relaxed);
    }
}

#[derive(Debug, Default)]
struct Shared {
    blackout: AtomicBool,
    up: Counters,
    down: Counters,
}

/// A running simulator. Dropping it stops all forwarding.
#[derive(Debug)]
pub struct Netsim {
    local_addr: SocketAddr,
    shared: Arc<Shared>,
    shutdown: watch::Sender<bool>,
}

impl Netsim {
    /// Binds the listener(s) and starts forwarding. Must be called within a Tokio runtime.
    ///
    /// # Errors
    ///
    /// Fails if the port cannot be bound for every enabled protocol.
    pub async fn start(config: NetsimConfig) -> io::Result<Self> {
        let (udp, tcp) = bind_same_port(&config).await?;
        let local_addr = match (&udp, &tcp) {
            (Some(socket), _) => socket.local_addr()?,
            (None, Some(listener)) => listener.local_addr()?,
            (None, None) => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidInput,
                    "neither UDP nor TCP enabled",
                ));
            }
        };
        let shared = Arc::new(Shared::default());
        let (shutdown, stop) = watch::channel(false);
        if let Some(socket) = udp {
            tokio::spawn(udp_listener(
                Arc::new(socket),
                config.clone(),
                shared.clone(),
                stop.clone(),
            ));
        }
        if let Some(listener) = tcp {
            tokio::spawn(tcp_listener(listener, config, shared.clone(), stop));
        }
        Ok(Self {
            local_addr,
            shared,
            shutdown,
        })
    }

    /// The address clients should connect to.
    #[must_use]
    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// Starts or ends a full outage in both directions.
    pub fn set_blackout(&self, blackout: bool) {
        self.shared.blackout.store(blackout, Ordering::Relaxed);
    }

    /// Counters of the client to upstream and upstream to client directions.
    #[must_use]
    pub fn stats(&self) -> (DirectionStats, DirectionStats) {
        (self.shared.up.snapshot(), self.shared.down.snapshot())
    }
}

impl Drop for Netsim {
    fn drop(&mut self) {
        let _ = self.shutdown.send(true);
    }
}

async fn bind_same_port(
    config: &NetsimConfig,
) -> io::Result<(Option<UdpSocket>, Option<TcpListener>)> {
    // With port 0 the UDP port may already be taken for TCP; retry with another one.
    let mut last_error = None;
    for _ in 0..16 {
        let udp = if config.udp {
            Some(UdpSocket::bind(config.listen).await?)
        } else {
            None
        };
        let port = match &udp {
            Some(socket) => socket.local_addr()?.port(),
            None => config.listen.port(),
        };
        if !config.tcp {
            return Ok((udp, None));
        }
        match TcpListener::bind(SocketAddr::new(config.listen.ip(), port)).await {
            Ok(listener) => return Ok((udp, Some(listener))),
            Err(error) if config.listen.port() == 0 && udp.is_some() => last_error = Some(error),
            Err(error) => return Err(error),
        }
    }
    Err(last_error.unwrap_or_else(|| io::Error::other("no common free port")))
}

/// A small, seedable PRNG (SplitMix64); quality is ample for loss and jitter.
#[derive(Debug, Clone)]
struct Rng(u64);

impl Rng {
    fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// Uniform in `[0, 1)`.
    #[allow(clippy::cast_precision_loss)]
    fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 / (1u64 << 53) as f64
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Verdict {
    Lost,
    QueueFull,
    /// Leaves the bottleneck at `depart` and arrives at `arrive`.
    Deliver {
        depart: Instant,
        arrive: Instant,
    },
}

/// Bottleneck queue, delay and loss of one direction, optionally shared across UDP flows.
#[derive(Debug)]
struct Shaper {
    config: LinkConfig,
    rng: Rng,
    next_free: Instant,
    last_arrival: Instant,
}

impl Shaper {
    fn new(config: LinkConfig, seed: u64) -> Self {
        let now = Instant::now();
        Self {
            config,
            rng: Rng(seed),
            next_free: now,
            last_arrival: now,
        }
    }

    /// Decides the fate of `len` bytes offered at `now`. Reliable traffic is never
    /// dropped and keeps its order.
    fn admit(&mut self, len: usize, now: Instant, reliable: bool) -> Verdict {
        if !reliable && self.config.loss > 0.0 && self.rng.next_f64() < self.config.loss {
            return Verdict::Lost;
        }
        let depart = match self.config.bandwidth {
            Some(rate) => {
                let start = self.next_free.max(now);
                let backlog = (start - now).as_secs_f64() * rate as f64;
                if !reliable && backlog > self.config.queue as f64 {
                    return Verdict::QueueFull;
                }
                self.next_free = start + Duration::from_secs_f64(len as f64 / rate as f64);
                self.next_free
            }
            None => now,
        };
        let jitter = self.config.jitter.mul_f64(self.rng.next_f64());
        let mut arrive = depart + self.config.delay + jitter;
        if reliable {
            arrive = arrive.max(self.last_arrival);
            self.last_arrival = arrive;
        }
        Verdict::Deliver { depart, arrive }
    }
}

struct UdpFlow {
    upstream: Arc<UdpSocket>,
    up: Mutex<Shaper>,
    last_seen: AtomicU64,
}

fn unspecified_for(addr: SocketAddr) -> SocketAddr {
    match addr {
        SocketAddr::V4(_) => SocketAddr::new(Ipv4Addr::UNSPECIFIED.into(), 0),
        SocketAddr::V6(_) => SocketAddr::new(Ipv6Addr::UNSPECIFIED.into(), 0),
    }
}

fn elapsed_millis(epoch: Instant) -> u64 {
    u64::try_from(epoch.elapsed().as_millis()).unwrap_or(u64::MAX)
}

async fn udp_listener(
    socket: Arc<UdpSocket>,
    config: NetsimConfig,
    shared: Arc<Shared>,
    mut stop: watch::Receiver<bool>,
) {
    let flows: Arc<Mutex<HashMap<SocketAddr, Arc<UdpFlow>>>> = Arc::default();
    let epoch = Instant::now();
    let mut seed = Rng(config.seed);
    let downlink = |seed| Arc::new(Mutex::new(Shaper::new(config.down, seed)));
    let shared_down = config.shared_downlink.then(|| downlink(seed.next_u64()));
    let mut buf = vec![0; MAX_DATAGRAM];
    loop {
        let (len, client) = tokio::select! {
            _ = stop.changed() => return,
            received = socket.recv_from(&mut buf) => match received {
                Ok(received) => received,
                // ICMP errors from earlier sends surface here on some platforms.
                Err(_) => continue,
            },
        };
        let existing = flows
            .lock()
            .expect("flow map poisoned")
            .get(&client)
            .cloned();
        let flow = match existing {
            Some(flow) => flow,
            None => {
                let Ok(upstream) = UdpSocket::bind(unspecified_for(config.upstream)).await else {
                    continue;
                };
                if upstream.connect(config.upstream).await.is_err() {
                    continue;
                }
                let flow = Arc::new(UdpFlow {
                    upstream: Arc::new(upstream),
                    up: Mutex::new(Shaper::new(config.up, seed.next_u64())),
                    last_seen: AtomicU64::new(elapsed_millis(epoch)),
                });
                flows
                    .lock()
                    .expect("flow map poisoned")
                    .insert(client, flow.clone());
                tokio::spawn(udp_downstream(
                    flow.clone(),
                    socket.clone(),
                    client,
                    shared_down
                        .clone()
                        .unwrap_or_else(|| downlink(seed.next_u64())),
                    shared.clone(),
                    flows.clone(),
                    epoch,
                    stop.clone(),
                ));
                flow
            }
        };
        flow.last_seen
            .store(elapsed_millis(epoch), Ordering::Relaxed);
        let verdict = flow
            .up
            .lock()
            .expect("shaper poisoned")
            .admit(len, Instant::now(), false);
        let upstream = flow.upstream.clone();
        forward_datagram(&shared, &shared.up, verdict, &buf[..len], move |data| {
            let upstream = upstream.clone();
            async move {
                let _ = upstream.send(&data).await;
            }
        });
    }
}

#[allow(clippy::too_many_arguments)]
async fn udp_downstream(
    flow: Arc<UdpFlow>,
    listener: Arc<UdpSocket>,
    client: SocketAddr,
    shaper: Arc<Mutex<Shaper>>,
    shared: Arc<Shared>,
    flows: Arc<Mutex<HashMap<SocketAddr, Arc<UdpFlow>>>>,
    epoch: Instant,
    mut stop: watch::Receiver<bool>,
) {
    let mut buf = vec![0; MAX_DATAGRAM];
    loop {
        let received = tokio::select! {
            _ = stop.changed() => return,
            received = tokio::time::timeout(UDP_FLOW_IDLE, flow.upstream.recv(&mut buf)) => received,
        };
        let len = match received {
            Ok(Ok(len)) => len,
            Ok(Err(_)) => continue,
            Err(_) => {
                let idle = elapsed_millis(epoch) - flow.last_seen.load(Ordering::Relaxed);
                if Duration::from_millis(idle) >= UDP_FLOW_IDLE {
                    flows.lock().expect("flow map poisoned").remove(&client);
                    return;
                }
                continue;
            }
        };
        flow.last_seen
            .store(elapsed_millis(epoch), Ordering::Relaxed);
        let verdict = shaper
            .lock()
            .expect("shaper poisoned")
            .admit(len, Instant::now(), false);
        let listener = listener.clone();
        forward_datagram(&shared, &shared.down, verdict, &buf[..len], move |data| {
            let listener = listener.clone();
            async move {
                let _ = listener.send_to(&data, client).await;
            }
        });
    }
}

fn forward_datagram<F, Fut>(
    shared: &Shared,
    counters: &Counters,
    verdict: Verdict,
    data: &[u8],
    send: F,
) where
    F: FnOnce(Bytes) -> Fut + Send + 'static,
    Fut: Future<Output = ()> + Send,
{
    counters
        .udp_input_bytes
        .fetch_add(data.len() as u64, Ordering::Relaxed);
    if shared.blackout.load(Ordering::Relaxed) {
        counters.blackout_dropped.fetch_add(1, Ordering::Relaxed);
        return;
    }
    match verdict {
        Verdict::Lost => {
            counters.lost.fetch_add(1, Ordering::Relaxed);
        }
        Verdict::QueueFull => {
            counters.queue_dropped.fetch_add(1, Ordering::Relaxed);
        }
        Verdict::Deliver { arrive, .. } => {
            counters.forwarded(data.len());
            let data = Bytes::copy_from_slice(data);
            tokio::spawn(async move {
                sleep_until(arrive).await;
                send(data).await;
            });
        }
    }
}

async fn tcp_listener(
    listener: TcpListener,
    config: NetsimConfig,
    shared: Arc<Shared>,
    mut stop: watch::Receiver<bool>,
) {
    let mut seed = Rng(config.seed ^ 0x7C9);
    loop {
        let client = tokio::select! {
            _ = stop.changed() => return,
            accepted = listener.accept() => match accepted {
                Ok((stream, _)) => stream,
                Err(_) => continue,
            },
        };
        let up = Shaper::new(config.up, seed.next_u64());
        let down = Shaper::new(config.down, seed.next_u64());
        tokio::spawn(tcp_connection(
            client,
            config.upstream,
            up,
            down,
            shared.clone(),
            stop.clone(),
        ));
    }
}

async fn tcp_connection(
    client: TcpStream,
    upstream: SocketAddr,
    up: Shaper,
    down: Shaper,
    shared: Arc<Shared>,
    stop: watch::Receiver<bool>,
) {
    let Ok(server) = TcpStream::connect(upstream).await else {
        return;
    };
    let _ = client.set_nodelay(true);
    let _ = server.set_nodelay(true);
    let (client_read, client_write) = client.into_split();
    let (server_read, server_write) = server.into_split();
    tokio::join!(
        tcp_pump(
            client_read,
            server_write,
            up,
            shared.clone(),
            true,
            stop.clone()
        ),
        tcp_pump(server_read, client_write, down, shared, false, stop),
    );
}

async fn tcp_pump(
    mut from: tokio::net::tcp::OwnedReadHalf,
    mut to: tokio::net::tcp::OwnedWriteHalf,
    mut shaper: Shaper,
    shared: Arc<Shared>,
    upward: bool,
    mut stop: watch::Receiver<bool>,
) {
    let (tx, mut rx) = mpsc::channel::<(Bytes, Instant)>(4096);
    let writer = async move {
        while let Some((data, arrive)) = rx.recv().await {
            sleep_until(arrive).await;
            if to.write_all(&data).await.is_err() {
                return;
            }
        }
        let _ = to.shutdown().await;
    };
    let reader = async move {
        let mut buf = vec![0; TCP_CHUNK];
        loop {
            let len = match from.read(&mut buf).await {
                Ok(0) | Err(_) => return,
                Ok(len) => len,
            };
            while shared.blackout.load(Ordering::Relaxed) {
                sleep(Duration::from_millis(10)).await;
            }
            let Verdict::Deliver { depart, arrive } = shaper.admit(len, Instant::now(), true)
            else {
                unreachable!("reliable traffic is never dropped");
            };
            // Pacing the reads keeps the bottleneck queue in the sender's socket buffer.
            sleep_until(depart).await;
            let counters = if upward { &shared.up } else { &shared.down };
            counters.forwarded(len);
            if tx
                .send((Bytes::copy_from_slice(&buf[..len]), arrive))
                .await
                .is_err()
            {
                return;
            }
        }
    };
    tokio::select! {
        _ = stop.changed() => {}
        () = async { tokio::join!(reader, writer); } => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn link(loss: f64, bandwidth: Option<u64>) -> LinkConfig {
        LinkConfig {
            delay: Duration::from_millis(20),
            jitter: Duration::from_millis(10),
            loss,
            bandwidth,
            queue: 10_000,
        }
    }

    #[tokio::test]
    async fn udp_input_includes_each_transmission_even_when_dropped() {
        let shared = Shared::default();
        let now = Instant::now();
        let deliver = Verdict::Deliver {
            depart: now,
            arrive: now,
        };
        for verdict in [Verdict::Lost, Verdict::QueueFull, deliver] {
            forward_datagram(&shared, &shared.down, verdict, &[7; 1200], |_| async {});
        }
        shared.blackout.store(true, Ordering::Relaxed);
        forward_datagram(&shared, &shared.down, deliver, &[8; 48], |_| async {});

        let down = shared.down.snapshot();
        assert_eq!(down.udp_input_bytes, 3648);
        assert_eq!(down.forwarded_bytes, 1200);
        assert_eq!(down.lost, 1);
        assert_eq!(down.queue_dropped, 1);
        assert_eq!(down.blackout_dropped, 1);
        assert_eq!(shared.up.snapshot().udp_input_bytes, 0);
    }

    #[tokio::test]
    async fn only_shared_downlinks_drop_the_second_clients_reply() {
        let addr: SocketAddr = "127.0.0.1:0".parse().unwrap();
        for shared in [false, true] {
            let server = UdpSocket::bind(addr).await.unwrap();
            let mut config = NetsimConfig::new(addr, server.local_addr().unwrap());
            config.tcp = false;
            config.shared_downlink = shared;
            // A single reply occupies the link for ten seconds. Count admissions
            // immediately so the test never needs to wait for delivery.
            config.down.bandwidth = Some(10);
            config.down.queue = 0;
            let sim = Netsim::start(config).await.unwrap();
            let clients = [
                UdpSocket::bind(addr).await.unwrap(),
                UdpSocket::bind(addr).await.unwrap(),
            ];
            tokio::time::timeout(Duration::from_secs(3), async {
                for client in &clients {
                    client.send_to(&[1], sim.local_addr()).await.unwrap();
                    let (_, peer) = server.recv_from(&mut [0; 1]).await.unwrap();
                    server.send_to(&[0; 100], peer).await.unwrap();
                }
                loop {
                    let (_, down) = sim.stats();
                    if down.forwarded + down.queue_dropped == 2 {
                        assert_eq!(down.queue_dropped, u64::from(shared));
                        break;
                    }
                    tokio::task::yield_now().await;
                }
            })
            .await
            .unwrap();
        }
    }

    #[test]
    fn loss_rate_matches_configuration() {
        let mut shaper = Shaper::new(link(0.1, None), 1);
        let now = Instant::now();
        let lost = (0..20_000)
            .filter(|_| shaper.admit(100, now, false) == Verdict::Lost)
            .count();
        assert!((1_700..2_300).contains(&lost), "lost {lost}");
    }

    #[test]
    fn delay_and_jitter_bound_arrival() {
        let mut shaper = Shaper::new(link(0.0, None), 2);
        let now = Instant::now();
        for _ in 0..1000 {
            let Verdict::Deliver { depart, arrive } = shaper.admit(100, now, false) else {
                panic!("no loss configured");
            };
            assert_eq!(depart, now);
            let delay = arrive - now;
            assert!(delay >= Duration::from_millis(20) && delay <= Duration::from_millis(30));
        }
    }

    #[test]
    fn bandwidth_serializes_and_tail_drops() {
        // 100 kB/s with a 10 kB queue: each 1 kB packet occupies 10 ms.
        let mut shaper = Shaper::new(link(0.0, Some(100_000)), 3);
        let now = Instant::now();
        let mut delivered = 0;
        let mut dropped = 0;
        for _ in 0..50 {
            match shaper.admit(1000, now, false) {
                Verdict::Deliver { depart, .. } => {
                    delivered += 1;
                    assert_eq!(depart - now, Duration::from_millis(10 * delivered));
                }
                Verdict::QueueFull => dropped += 1,
                Verdict::Lost => panic!("no loss configured"),
            }
        }
        assert_eq!(
            delivered, 11,
            "queue holds 10 kB beyond the packet in service"
        );
        assert_eq!(dropped, 39);
    }

    #[test]
    fn reliable_traffic_keeps_order_and_is_never_dropped() {
        let mut shaper = Shaper::new(
            LinkConfig {
                jitter: Duration::from_millis(50),
                loss: 1.0,
                ..link(1.0, Some(1000))
            },
            4,
        );
        let now = Instant::now();
        let mut last = now;
        for _ in 0..100 {
            let Verdict::Deliver { arrive, .. } = shaper.admit(100, now, true) else {
                panic!("reliable traffic dropped");
            };
            assert!(arrive >= last);
            last = arrive;
        }
    }
}
