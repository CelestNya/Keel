//! One logical byte stream can outlive a timed-out QUIC connection.
//! A single task owns both cursors and is the only task allowed to deliver bytes.

mod accept;
mod auth;
mod dial;
mod history;
mod registry;
mod stream;

#[cfg(test)]
mod tests;

use super::{CloseReason, QuicConnection};
use std::time::Duration;

pub(super) use accept::serve;
pub(super) use dial::Dialer;
pub(super) use registry::Registry;
pub(super) use stream::{Link, Stream};

const NEW: u8 = 0;
const RESUME: u8 = 1;
const CONFIRM: u8 = 2;
const ATTEMPT: Duration = Duration::from_secs(2);

fn recoverable(reason: &CloseReason, handle: &QuicConnection, received: u64) -> bool {
    received > 0
        && !handle.is_closing()
        && matches!(reason, CloseReason::TimedOut | CloseReason::Reset)
}

fn terminate(handle: &QuicConnection, events: &dyn super::ConnectionEvents, reason: CloseReason) {
    let reason = if handle.is_closing() {
        CloseReason::Local
    } else {
        reason
    };
    handle.finish(events, &reason);
}
