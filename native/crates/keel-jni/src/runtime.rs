//! The Tokio runtime that drives all QUIC I/O.

use std::sync::OnceLock;

use tokio::runtime::{Handle, Runtime};

use crate::error::{Error, Result};

static RUNTIME: OnceLock<Runtime> = OnceLock::new();

/// Starts the runtime with `io_threads` workers. Later calls are no-ops.
pub(crate) fn initialize(io_threads: usize) -> Result<()> {
    if RUNTIME.get().is_some() {
        return Ok(());
    }
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(io_threads.max(1))
        .thread_name("keel-io")
        // A cancelled race may drop a listener on a different worker than
        // the one that invoked its Java callback. Attach both before use.
        .on_thread_start(|| {
            if let Some(jvm) = crate::jvm::get() {
                jvm.with_env(|_| Ok(()));
            }
        })
        .enable_all()
        .build()
        .map_err(|error| Error::invalid(format!("cannot start I/O runtime: {error}")))?;
    let _ = RUNTIME.set(runtime);
    Ok(())
}

/// Handle to the runtime.
pub(crate) fn handle() -> Result<&'static Handle> {
    RUNTIME
        .get()
        .map(Runtime::handle)
        .ok_or_else(|| Error::invalid("NativeBridge.initialize has not been called"))
}
