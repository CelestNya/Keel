//! QUIC client connections.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use quinn::{Endpoint, EndpointConfig, TokioRuntime};
use tokio::runtime::Handle;

use super::connection::{Command, QuicConnection};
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
    let connecting = endpoint.connect_with(config, remote, server_name)?;
    let (handle, commands) = QuicConnection::new(remote);
    runtime.spawn(run(
        endpoint,
        connecting,
        handle.clone(),
        commands,
        timeout,
        events,
    ));
    Ok(handle)
}

async fn run(
    endpoint: Endpoint,
    connecting: quinn::Connecting,
    handle: Arc<QuicConnection>,
    commands: tokio::sync::mpsc::UnboundedReceiver<Command>,
    timeout: Duration,
    events: Arc<dyn ConnectionEvents>,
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
            handle
                .drive(connection, send, recv, commands, &*events)
                .await;
        }
        Err(reason) => handle.finish(&*events, &reason),
    }
    let _ = tokio::time::timeout(DRAIN_TIMEOUT, endpoint.wait_idle()).await;
}
