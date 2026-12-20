//! Client recovery. Retries share one deadline and never start a fresh game session.

use quinn::{ClientConfig, Endpoint};
use std::net::SocketAddr;
use std::time::Duration;
use tokio::time::{sleep, timeout};

use super::auth::{self, Role, Ticket};
use super::{ATTEMPT, Link, NEW, RESUME, Stream, recoverable, terminate};
use crate::quic::{CloseReason, ConnectionEvents, QuicConnection};

pub(in crate::quic) struct Dialer {
    pub endpoint: Endpoint,
    pub remote: SocketAddr,
    pub name: String,
    pub config: ClientConfig,
    pub grace: Duration,
}

impl Dialer {
    pub(in crate::quic) async fn drive(
        &self,
        mut link: Link,
        handle: &QuicConnection,
        mut stream: Stream,
        events: &dyn ConnectionEvents,
    ) {
        let Some(ticket) = Ticket::issue(&link.connection) else {
            return terminate(
                handle,
                events,
                CloseReason::Transport("TLS exporter unavailable".into()),
            );
        };
        if let Err(error) = link.send.write_all(&[NEW]).await {
            return terminate(handle, events, error.into());
        }
        let mut generation = 0;
        let mut offset = 0;
        loop {
            let reason = stream.run(&mut link, offset, events).await;
            if !recoverable(&reason, handle, stream.received) || self.grace.is_zero() {
                return terminate(handle, events, reason);
            }
            handle.recovering();
            let retry = self.retry(&ticket, &mut generation, &stream);
            let result = tokio::select! {
                result = timeout(self.grace, retry) => result,
                () = handle.close_requested() => return terminate(handle, events, CloseReason::Local),
            };
            let Ok((replacement, cursor)) = result else {
                return terminate(handle, events, CloseReason::TimedOut);
            };
            link = replacement;
            offset = cursor;
            handle.attach(link.connection.clone());
            log::info!("QUIC client resumed the existing stream");
        }
    }

    async fn retry(&self, ticket: &Ticket, generation: &mut u64, stream: &Stream) -> (Link, u64) {
        let mut pause = Duration::from_millis(250);
        loop {
            *generation += 1;
            if let Ok(Some(result)) =
                timeout(ATTEMPT, self.attempt(ticket, *generation, stream)).await
            {
                return result;
            }
            sleep(pause).await;
            pause = (pause * 2).min(Duration::from_secs(1));
        }
    }

    async fn attempt(
        &self,
        ticket: &Ticket,
        generation: u64,
        stream: &Stream,
    ) -> Option<(Link, u64)> {
        let connection = self
            .endpoint
            .connect_with(self.config.clone(), self.remote, &self.name)
            .ok()?
            .await
            .ok()?;
        let binding = auth::binding(&connection)?;
        let (mut send, mut recv) = connection.open_bi().await.ok()?;
        let proof = ticket.sign(Role::Request, &binding, generation, stream.received);
        let request = [&[RESUME][..], &ticket.id, &proof].concat();
        send.write_all(&request).await.ok()?;
        let mut reply = [0; 48];
        recv.read_exact(&mut reply).await.ok()?;
        let (sequence, offset) = ticket.verify(Role::Reply, &binding, &reply)?;
        if sequence != generation || !stream.can_replay(offset) {
            return None;
        }
        // A timed-out attempt may have reached the server even when we
        // never received its reply. Commit only after validating both cursors.
        send.write_all(&[super::CONFIRM]).await.ok()?;
        Some((
            Link {
                connection,
                send,
                recv,
            },
            offset,
        ))
    }
}
