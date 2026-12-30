//! Server admission and handoff. A replacement never invokes the game acceptor.

use std::sync::Arc;
use std::time::Duration;
use tokio::time::timeout;

use super::auth::{Role, Ticket};
use super::registry::{Registration, Replacement};
use super::{ATTEMPT, Link, NEW, RESUME, Registry, Stream, recoverable, terminate};
use crate::quic::{AcceptHandler, CloseReason, ConnectionEvents, QuicConnection};

pub(in crate::quic) async fn serve(
    mut link: Link,
    registry: Arc<Registry>,
    handler: Arc<dyn AcceptHandler>,
    grace: Duration,
) {
    // Bound preface reads before allocating a game connection or replay window.
    let request = timeout(ATTEMPT, preface(&mut link)).await;
    match request {
        Ok(Some(Preface::Resume(id, proof))) => {
            if !grace.is_zero() {
                registry.route(link, id, &proof);
            }
            return;
        }
        Ok(Some(Preface::Fresh)) => {}
        _ => return,
    }
    let Some(ticket) = Ticket::issue(&link.connection) else {
        return;
    };
    let (handle, commands) = QuicConnection::new(link.connection.remote_address());
    handle.attach(link.connection.clone());
    let Some(events) = handler.on_accept(handle.clone()) else {
        link.connection.close(1u32.into(), b"connection refused");
        return;
    };
    let registration = registry.register(ticket);
    drop(registry);
    drop(handler);
    let reason = drive(
        link,
        &handle,
        Stream::new(commands, !grace.is_zero()),
        &*events,
        registration,
        grace,
    )
    .await;
    terminate(&handle, &*events, reason);
}

enum Preface {
    Fresh,
    Resume(super::auth::Id, super::auth::Proof),
}

async fn preface(link: &mut Link) -> Option<Preface> {
    let mut tag = [0];
    link.recv.read_exact(&mut tag).await.ok()?;
    match tag[0] {
        NEW => Some(Preface::Fresh),
        RESUME => {
            let mut id = [0; 16];
            let mut proof = [0; 48];
            link.recv.read_exact(&mut id).await.ok()?;
            link.recv.read_exact(&mut proof).await.ok()?;
            Some(Preface::Resume(id, proof))
        }
        _ => None,
    }
}

async fn drive(
    mut link: Link,
    handle: &QuicConnection,
    mut stream: Stream,
    events: &dyn ConnectionEvents,
    mut registration: Registration,
    grace: Duration,
) -> CloseReason {
    let mut offset = 0;
    loop {
        // The two idle timers need not expire together. A verified replacement
        // may reach the server while its old path is still waiting for packets.
        let first = tokio::select! {
            reason = stream.run(&mut link, offset, events) => {
                if !recoverable(&reason, handle, stream.received) || grace.is_zero() {
                    return reason;
                }
                None
            }
            candidate = registration.inbox.recv() => match candidate {
                None => {
                    // Registry shutdown can beat Quinn's queued endpoint close. Dropping
                    // the last link here would otherwise send an empty close reason.
                    link.connection.close(0u32.into(), crate::quic::SERVER_CLOSE_REASON);
                    return CloseReason::Local;
                }
                Some(candidate) => Some(candidate),
            },
        };
        if handle.is_closing() {
            return CloseReason::Local;
        }
        handle.recovering();
        let handoff = replace(&mut registration, first, &stream);
        let next = tokio::select! {
            result = timeout(grace, handoff) => match result {
                Ok(Some(candidate)) => candidate,
                Ok(None) => return CloseReason::Local,
                Err(_) => return CloseReason::TimedOut,
            },
            () = handle.close_requested() => return CloseReason::Local,
        };
        offset = next.offset;
        link = next.link;
        handle.attach(link.connection.clone());
        log::info!("QUIC server resumed the existing stream");
    }
}

/// All attempts share the original grace deadline. A lost response or abandoned
/// candidate must not cause a FIN to be delivered to the game.
async fn replace(
    registration: &mut Registration,
    mut candidate: Option<Replacement>,
    stream: &Stream,
) -> Option<Replacement> {
    loop {
        let mut next = match candidate.take() {
            Some(link) => link,
            None => registration.inbox.recv().await?,
        };
        if !stream.can_replay(next.offset) {
            continue;
        }
        let reply =
            registration
                .ticket
                .sign(Role::Reply, &next.binding, next.generation, stream.received);
        if next.link.send.write_all(&reply).await.is_err() {
            continue;
        }
        let mut confirm = [0];
        tokio::select! {
            result = next.link.recv.read_exact(&mut confirm) => {
                if result.is_ok() && confirm == [super::CONFIRM] {
                    return Some(next);
                }
            }
            newer = registration.inbox.recv() => candidate = Some(newer?),
        }
    }
}
