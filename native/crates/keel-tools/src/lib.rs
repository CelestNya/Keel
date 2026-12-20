//! Measurement tools for Keel.
//!
//! * [`netsim`] — a userspace proxy that adds delay, jitter, loss, bandwidth limits and
//!   outages to UDP (QUIC) and TCP traffic on the same port. Used by the integration
//!   tests and by the `keel-netsim` binary for manual testing with real clients.
//! * [`trace`] — a reader for the packet traces recorded by the mod
//!   (`dev.keel.netty.TraceWriter`).
//! * [`bench`] — replays traces through different encodings to compare their size and
//!   speed (`keel-trace` binary).

#![forbid(unsafe_code)]
#![warn(missing_docs)]

pub mod bench;
pub mod netsim;
pub mod parse;
pub mod trace;
