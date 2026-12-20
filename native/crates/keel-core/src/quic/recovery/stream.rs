//! Logical stream state. Neither half borrows a physical connection between polls.

use bytes::Buf;
use quinn::{Connection, RecvStream, SendStream, VarInt};
use tokio::sync::mpsc;

use super::history::History;
use crate::quic::{CloseReason, ConnectionEvents, connection::Command};

pub(in crate::quic) struct Link {
    pub connection: Connection,
    pub send: SendStream,
    pub recv: RecvStream,
}

pub(in crate::quic) struct Stream {
    pub(super) received: u64,
    writer: Writer,
}

struct Writer {
    history: History,
    commands: mpsc::UnboundedReceiver<Command>,
    pending: Option<Command>,
}

impl Stream {
    pub(in crate::quic) fn new(commands: mpsc::UnboundedReceiver<Command>) -> Self {
        Self {
            received: 0,
            writer: Writer {
                history: History::default(),
                commands,
                pending: None,
            },
        }
    }

    pub(super) fn can_replay(&self, offset: u64) -> bool {
        self.writer.history.contains(offset)
    }

    pub(super) async fn run(
        &mut self,
        link: &mut Link,
        offset: u64,
        events: &dyn ConnectionEvents,
    ) -> CloseReason {
        tokio::select! {
            reason = read(&mut link.recv, &mut self.received, events) => reason,
            reason = self.writer.run(&link.connection, &mut link.send, offset, events) => reason,
        }
    }
}

async fn read(
    recv: &mut RecvStream,
    received: &mut u64,
    events: &dyn ConnectionEvents,
) -> CloseReason {
    loop {
        match recv.read_chunk(usize::MAX, true).await {
            Ok(Some(chunk)) => {
                events.on_data(&chunk.bytes);
                *received += chunk.bytes.len() as u64;
            }
            Ok(None) => return CloseReason::PeerFinished,
            Err(error) => return error.into(),
        }
    }
}

impl Writer {
    async fn run(
        &mut self,
        connection: &Connection,
        send: &mut SendStream,
        offset: u64,
        events: &dyn ConnectionEvents,
    ) -> CloseReason {
        let Some((left, right)) = self.history.resume(offset) else {
            return CloseReason::Transport("resume offset outside retained history".into());
        };
        for part in [left, right] {
            if let Err(error) = send.write_all(part).await {
                return error.into();
            }
        }
        loop {
            if self.pending.is_none() {
                self.pending = self.commands.recv().await;
            }
            match &mut self.pending {
                Some(Command::Send { bytes, notify, .. }) => {
                    // write() is cancellation safe. Commit its prefix before any
                    // other await, retaining the permit and suffix across outages.
                    while !bytes.is_empty() {
                        match send.write(bytes).await {
                            Ok(n) => {
                                self.history.append(&bytes[..n]);
                                bytes.advance(n);
                            }
                            Err(error) => return error.into(),
                        }
                    }
                    let notify = *notify;
                    self.pending = None;
                    if notify {
                        events.on_writable();
                    }
                }
                Some(Command::Close { code, reason }) => {
                    if send.finish().is_ok() {
                        let _ =
                            tokio::time::timeout(std::time::Duration::from_secs(1), send.stopped())
                                .await;
                    }
                    connection.close(VarInt::from_u32(*code), reason.as_bytes());
                    return CloseReason::Local;
                }
                None => return CloseReason::Local,
            }
        }
    }
}
