//! Per-connection state and the I/O loop that drives it.

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use bytes::Bytes;
use quinn::{RecvStream, SendStream, VarInt};
use tokio::sync::{Notify, OwnedSemaphorePermit, Semaphore, mpsc};

use super::{CloseReason, ConnectionEvents, QuicError};

/// Upper bound of buffers handed to quinn in one vectored write.
const MAX_WRITE_BATCH: usize = 64;

// Account for queued messages (including small writes) until quinn accepts them.
const SEND_BUDGET: usize = 16 << 20;
const HIGH_WATER: usize = 256 << 10;

/// A handle to a QUIC connection, shared between the transport and its owner.
#[derive(Debug)]
pub struct QuicConnection {
    remote: SocketAddr,
    budget: Arc<Semaphore>,
    commands: mpsc::UnboundedSender<Command>,
    connection: OnceLock<quinn::Connection>,
    close_requested: Notify,
    closing: AtomicBool,
    closed: AtomicBool,
}

#[derive(Debug)]
pub(super) enum Command {
    Send(Bytes, OwnedSemaphorePermit, bool),
    Close { code: u32, reason: String },
}

/// A snapshot of transport statistics.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct ConnectionStats {
    /// Smoothed round-trip time.
    pub rtt: Duration,
    /// Lowest round-trip time observed, ignoring the peer's ACK delay.
    pub min_rtt: Duration,
    /// Current congestion window in bytes.
    pub congestion_window: u64,
    /// Times the congestion controller reacted to loss or ECN marks.
    pub congestion_events: u64,
    /// Packets sent so far.
    pub sent_packets: u64,
    /// Packets declared lost so far, excluding MTU probes.
    pub lost_packets: u64,
    /// Bytes in packets declared lost so far, excluding MTU probes.
    pub lost_bytes: u64,
    /// UDP payload bytes sent, including QUIC overhead and retransmissions.
    pub udp_tx_bytes: u64,
    /// UDP payload bytes received.
    pub udp_rx_bytes: u64,
    /// Largest UDP payload the path currently supports.
    pub mtu: u16,
}

impl QuicConnection {
    pub(super) fn new(remote: SocketAddr) -> (Arc<Self>, mpsc::UnboundedReceiver<Command>) {
        let (commands, receiver) = mpsc::unbounded_channel();
        let connection = Arc::new(Self {
            remote,
            budget: Arc::new(Semaphore::new(SEND_BUDGET)),
            commands,
            connection: OnceLock::new(),
            close_requested: Notify::new(),
            closing: AtomicBool::new(false),
            closed: AtomicBool::new(false),
        });
        (connection, receiver)
    }

    /// Current QUIC peer address, which can change after path migration.
    #[must_use]
    pub fn remote_address(&self) -> SocketAddr {
        self.connection
            .get()
            .map_or(self.remote, quinn::Connection::remote_address)
    }

    /// Queues `data` for transmission. Data sent before the handshake completes is
    /// buffered and flushed once the stream is open.
    ///
    /// # Errors
    ///
    /// Returns [`QuicError::Closed`] once the connection has terminated, or
    /// [`QuicError::QueueFull`] when a slow peer exhausts the send budget.
    pub fn send(&self, data: Bytes) -> Result<(), QuicError> {
        self.enqueue(data, false).map(|_| ())
    }

    /// Queues a write from a single producer. On true, wait for
    /// [`ConnectionEvents::on_writable`] or close before submitting more.
    ///
    /// # Errors
    ///
    /// As for [`Self::send`].
    pub fn send_with_pressure(&self, data: Bytes) -> Result<bool, QuicError> {
        self.enqueue(data, true)
    }

    fn enqueue(&self, data: Bytes, monitor: bool) -> Result<bool, QuicError> {
        if self.is_closed() || self.closing.load(Ordering::Acquire) {
            return Err(QuicError::Closed);
        }
        let cost = u32::try_from(data.len().max(256)).map_err(|_| QuicError::QueueFull)?;
        let permit = self
            .budget
            .clone()
            .try_acquire_many_owned(cost)
            .map_err(|_| QuicError::QueueFull)?;
        // Mark the command itself so even an immediate drain cannot lose the wakeup.
        let pause = monitor && self.budget.available_permits() <= SEND_BUDGET - HIGH_WATER;
        self.commands
            .send(Command::Send(data, permit, pause))
            .map_err(|_| QuicError::Closed)?;
        Ok(pause)
    }

    /// Closes the connection after flushing queued data. Idempotent.
    pub fn close(&self, code: u32, reason: &str) {
        if self.closing.swap(true, Ordering::AcqRel) {
            return;
        }
        let _ = self.commands.send(Command::Close {
            code,
            reason: reason.to_owned(),
        });
        // Wakes a client that is still connecting; the permit is harmless otherwise.
        self.close_requested.notify_one();
    }

    /// Returns `true` once the connection has terminated.
    #[must_use]
    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::Acquire)
    }

    /// Current transport statistics, or `None` before the handshake completed.
    #[must_use]
    pub fn stats(&self) -> Option<ConnectionStats> {
        let connection = self.connection.get()?;
        let stats = connection.stats();
        Some(ConnectionStats {
            rtt: connection.rtt(),
            min_rtt: stats.path.min_rtt,
            congestion_window: stats.path.cwnd,
            congestion_events: stats.path.congestion_events,
            sent_packets: stats.path.sent_packets,
            lost_packets: stats.path.lost_packets,
            lost_bytes: stats.path.lost_bytes,
            udp_tx_bytes: stats.udp_tx.bytes,
            udp_rx_bytes: stats.udp_rx.bytes,
            mtu: stats.path.current_mtu,
        })
    }

    pub(super) fn attach(&self, connection: quinn::Connection) {
        let _ = self.connection.set(connection);
    }

    pub(super) async fn close_requested(&self) {
        self.close_requested.notified().await;
    }

    /// Runs the connection until either direction terminates, then closes it and
    /// reports the reason to `events`.
    pub(super) async fn drive(
        &self,
        connection: quinn::Connection,
        send: SendStream,
        recv: RecvStream,
        commands: mpsc::UnboundedReceiver<Command>,
        events: &dyn ConnectionEvents,
    ) {
        let reason = tokio::select! {
            reason = read_loop(recv, events) => reason,
            reason = write_loop(&connection, send, commands, events) => reason,
        };
        if reason != CloseReason::Local {
            connection.close(VarInt::from_u32(0), b"");
        }
        // A peer can acknowledge our FIN and close while the write loop is draining.
        if self.closing.load(Ordering::Acquire) {
            self.finish(events, &CloseReason::Local);
        } else {
            self.finish(events, &reason);
        }
    }

    /// Marks the connection closed and notifies `events`.
    pub(super) fn finish(&self, events: &dyn ConnectionEvents, reason: &CloseReason) {
        if !self.closed.swap(true, Ordering::AcqRel) {
            log::debug!("QUIC connection to {} ended: {reason}", self.remote);
            events.on_closed(reason);
        }
    }
}

async fn read_loop(mut recv: RecvStream, events: &dyn ConnectionEvents) -> CloseReason {
    loop {
        match recv.read_chunk(usize::MAX, true).await {
            Ok(Some(chunk)) => events.on_data(&chunk.bytes),
            Ok(None) => return CloseReason::PeerFinished,
            Err(error) => return error.into(),
        }
    }
}

async fn write_loop(
    connection: &quinn::Connection,
    mut send: SendStream,
    mut commands: mpsc::UnboundedReceiver<Command>,
    events: &dyn ConnectionEvents,
) -> CloseReason {
    let mut batch = Vec::with_capacity(MAX_WRITE_BATCH);
    let mut permits = Vec::with_capacity(MAX_WRITE_BATCH);
    while let Some(first) = commands.recv().await {
        // Coalesce everything already queued into one vectored write.
        let mut close = None;
        let mut notify = false;
        let mut next = Some(first);
        while let Some(command) = next.take() {
            match command {
                Command::Send(data, permit, pause) => {
                    notify |= pause;
                    batch.push(data);
                    permits.push(permit);
                }
                Command::Close { code, reason } => {
                    close = Some((code, reason));
                    break;
                }
            }
            if batch.len() < MAX_WRITE_BATCH {
                next = commands.try_recv().ok();
            }
        }
        if !batch.is_empty() {
            if let Err(error) = send.write_all_chunks(&mut batch).await {
                return error.into();
            }
            batch.clear();
            permits.clear();
            if notify {
                events.on_writable();
            }
        }
        if let Some((code, reason)) = close {
            // An immediate CONNECTION_CLOSE can discard a final status or disconnect packet.
            if send.finish().is_ok() {
                let _ = tokio::time::timeout(Duration::from_secs(1), send.stopped()).await;
            }
            connection.close(VarInt::from_u32(code), reason.as_bytes());
            return CloseReason::Local;
        }
    }
    CloseReason::Local
}
