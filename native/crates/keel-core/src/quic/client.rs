//! QUIC client connections.

use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;

use quinn::{Endpoint, EndpointConfig, TokioRuntime};
use tokio::runtime::Handle;

use super::connection::QuicConnection;
use super::recovery::{Dialer, Link, Stream};
use super::{CloseReason, ConnectionEvents, QuicError, TransportSettings, socket, tls};

/// Grace period for delivering the final CONNECTION_CLOSE before the socket is dropped.
const DRAIN_TIMEOUT: Duration = Duration::from_secs(1);

/// Starts connecting to `remote` and returns immediately.
///
/// Progress is reported through `events`: [`on_connected`] once the stream is open,
/// or [`on_closed`] if the attempt fails or exceeds `timeout`. Each connection uses its
/// own ephemeral UDP socket, which is released when the connection ends.
///
/// [`on_connected`]: ConnectionEvents::on_connected
/// [`on_closed`]: ConnectionEvents::on_closed
///
/// # Errors
///
/// Fails synchronously if the socket cannot be created or the configuration is invalid.
pub fn connect(
    runtime: &Handle,
    remote: SocketAddr,
    server_name: &str,
    settings: &TransportSettings,
    timeout: Duration,
    events: Arc<dyn ConnectionEvents>,
) -> Result<Arc<QuicConnection>, QuicError> {
    connect_with_route(
        runtime,
        remote,
        server_name,
        settings,
        timeout,
        events,
        move || {
            // UDP connect asks the OS to select a source address. No packet is sent.
            let probe = socket::bind_client(remote).ok()?;
            probe.connect(remote).ok()?;
            Some(probe.local_addr().ok()?.ip())
        },
    )
}

pub(super) fn connect_with_route(
    runtime: &Handle,
    remote: SocketAddr,
    server_name: &str,
    settings: &TransportSettings,
    timeout: Duration,
    events: Arc<dyn ConnectionEvents>,
    route: impl FnMut() -> Option<IpAddr> + Send + 'static,
) -> Result<Arc<QuicConnection>, QuicError> {
    let config = tls::client_config(settings)?;
    let socket = socket::bind_client(remote).map_err(QuicError::Bind)?;
    // Both calls spawn background tasks and must run inside the runtime's context.
    let _guard = runtime.enter();
    let endpoint = Endpoint::new(
        EndpointConfig::default(),
        None,
        socket,
        Arc::new(TokioRuntime),
    )
    .map_err(QuicError::Bind)?;
    let connecting = endpoint.connect_with(config.clone(), remote, server_name)?;
    let dialer = Dialer {
        endpoint,
        config,
        remote,
        name: server_name.to_owned(),
        grace: settings.resume_grace,
    };
    let (handle, commands) = QuicConnection::new(remote);
    runtime.spawn(run(
        dialer,
        connecting,
        handle.clone(),
        Stream::new(commands, !settings.resume_grace.is_zero()),
        timeout,
        events,
        route,
    ));
    Ok(handle)
}

async fn run(
    dialer: Dialer,
    connecting: quinn::Connecting,
    handle: Arc<QuicConnection>,
    stream: Stream,
    timeout: Duration,
    events: Arc<dyn ConnectionEvents>,
    route: impl FnMut() -> Option<IpAddr>,
) {
    let establish = async {
        let connection = connecting.await?;
        let (send, recv) = connection.open_bi().await?;
        Ok::<_, quinn::ConnectionError>((connection, send, recv))
    };
    let outcome = tokio::select! {
        result = tokio::time::timeout(timeout, establish) => match result {
            Ok(Ok(streams)) => Ok(streams),
            Ok(Err(error)) => Err(CloseReason::ConnectFailed(error.to_string())),
            Err(_) => Err(CloseReason::ConnectFailed(format!("no response within {timeout:?}"))),
        },
        () = handle.close_requested() => Err(CloseReason::Local),
    };
    match outcome {
        Ok((connection, send, recv)) => {
            handle.attach(connection.clone());
            events.on_connected();
            tokio::select! {
                () = dialer.drive(Link {connection, send, recv}, &handle, stream, &*events) => {}
                () = watch_route(&dialer.endpoint, handle.remote_address(), route) => {}
            }
        }
        Err(reason) => handle.finish(&*events, &reason),
    }
    let _ = tokio::time::timeout(DRAIN_TIMEOUT, dialer.endpoint.wait_idle()).await;
}

/// Runs only while the connected client owns this endpoint. Retain the old
/// socket through outages and retry a failed rebind on the next sample.
async fn watch_route(
    endpoint: &Endpoint,
    remote: SocketAddr,
    mut route: impl FnMut() -> Option<IpAddr>,
) {
    let mut previous = route();
    loop {
        tokio::time::sleep(Duration::from_secs(1)).await;
        let Some(source) = route() else {
            previous = None;
            continue;
        };
        if previous == Some(source) {
            continue;
        }
        match socket::bind_client(remote).and_then(|socket| endpoint.rebind(socket)) {
            Ok(()) => {
                previous = Some(source);
                log::info!("Rebound QUIC client socket after a route change");
            }
            Err(error) => log::debug!("Could not rebind QUIC client socket: {error}"),
        }
    }
}
