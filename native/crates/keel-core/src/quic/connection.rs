//! Stable session handle, close notification and bounded outbound command queue.

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use bytes::Bytes;
use tokio::sync::{Notify, OwnedSemaphorePermit, Semaphore, mpsc};

use super::stats::Paths;
use super::{CloseReason, ConnectionEvents, ConnectionStats, QuicError};

// Account for queued messages (including small writes) until quinn accepts them.
const SEND_BUDGET: usize = 16 << 20;
const HIGH_WATER: usize = 256 << 10;

/// A handle to a QUIC connection, shared between the transport and its owner.
#[derive(Debug)]
pub struct QuicConnection {
    remote: SocketAddr,
    budget: Arc<Semaphore>,
    commands: mpsc::UnboundedSender<Command>,
    paths: Mutex<Paths>,
    close_requested: Notify,
    closing: AtomicBool,
    closed: AtomicBool,
}

#[derive(Debug)]
pub(super) enum Command {
    Send {
        bytes: Bytes,
        _permit: OwnedSemaphorePermit,
        notify: bool,
    },
    Close {
        code: u32,
        reason: String,
    },
}

impl QuicConnection {
    pub(super) fn new(remote: SocketAddr) -> (Arc<Self>, mpsc::UnboundedReceiver<Command>) {
        let (commands, receiver) = mpsc::unbounded_channel();
        let connection = Arc::new(Self {
            remote,
            budget: Arc::new(Semaphore::new(SEND_BUDGET)),
            commands,
            paths: Mutex::default(),
            close_requested: Notify::new(),
            closing: AtomicBool::new(false),
            closed: AtomicBool::new(false),
        });
        (connection, receiver)
    }

    /// Current QUIC peer address, which can change after path migration.
    #[must_use]
    pub fn remote_address(&self) -> SocketAddr {
        self.paths
            .lock()
            .expect("path state")
            .remote()
            .unwrap_or(self.remote)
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
            .send(Command::Send {
                bytes: data,
                _permit: permit,
                notify: pause,
            })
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

    /// Outstanding command budget, including the currently submitted batch.
    #[must_use]
    pub fn queued_bytes(&self) -> usize {
        SEND_BUDGET - self.budget.available_permits()
    }

    /// Current transport statistics, or `None` before the handshake completed.
    #[must_use]
    pub fn stats(&self) -> Option<ConnectionStats> {
        self.paths.lock().expect("path state").snapshot()
    }

    pub(super) fn attach(&self, connection: quinn::Connection) {
        self.paths.lock().expect("path state").attach(connection);
    }

    pub(super) fn recovering(&self) {
        self.paths.lock().expect("path state").suspend();
    }

    pub(super) fn is_closing(&self) -> bool {
        self.closing.load(Ordering::Acquire)
    }

    pub(super) async fn close_requested(&self) {
        self.close_requested.notified().await;
    }

    /// Marks the connection closed and notifies `events`.
    pub(super) fn finish(&self, events: &dyn ConnectionEvents, reason: &CloseReason) {
        if !self.closed.swap(true, Ordering::AcqRel) {
            log::debug!("QUIC connection to {} ended: {reason}", self.remote);
            events.on_closed(reason);
        }
    }
}
