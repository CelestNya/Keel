//! Transport-agnostic core of NetTest's native networking layer.
//!
//! The crate is split into four layers, each usable on its own:
//!
//! * [`protocol`] — the NetTest wire format: VarInts, handshake messages and frames.
//! * [`codec`] — batch compression with long-lived (streaming) contexts.
//! * [`session`] — a sans-IO state machine that turns Minecraft's byte stream into
//!   NetTest frames and back. It owns no sockets and can therefore sit behind any
//!   transport (a Netty TCP channel, a QUIC stream, or an in-memory test harness).
//! * [`quic`] — a QUIC byte-stream transport built on `quinn`.
//!
//! Nothing in this crate knows about the JVM; bindings live in `nettest-jni`.

#![forbid(unsafe_code)]
#![warn(missing_docs)]

pub mod codec;
pub mod protocol;
pub mod quic;
pub mod session;

/// Version of this crate, reported to the JVM for diagnostics.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
