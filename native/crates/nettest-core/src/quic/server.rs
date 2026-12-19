//! QUIC server endpoint.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use quinn::{Endpoint, EndpointConfig, Incoming, TokioRuntime, VarInt};
use tokio::runtime::Handle;

use super::connection::QuicConnection;
use super::{AcceptHandler, QuicError, TransportSettings, socket, tls};

/// How long a client may take to open its stream after the handshake.
const STREAM_ACCEPT_TIMEOUT: Duration = Duration::from_secs(10);

/// Application error code sent when the handler refuses a connection.
const REFUSED: u32 = 1;

/// A listening QUIC endpoint. Dropping it closes the endpoint and all connections.
#[derive(Debug)]
pub struct QuicServer {
    endpoint: Endpoint,
    local_addr: SocketAddr,
}

impl QuicServer {
    /// Binds `addr` and starts accepting connections on `runtime`.
    ///
    /// # Errors
    ///
    /// Fails if the socket cannot be bound or the TLS configuration is invalid.
    pub fn bind(
        runtime: &Handle,
        addr: SocketAddr,
        settings: &TransportSettings,
        handler: Arc<dyn AcceptHandler>,
    ) -> Result<Self, QuicError> {
        let config = tls::server_config(settings)?;
        let socket = socket::bind_server(addr).map_err(QuicError::Bind)?;
        let endpoint = {
            let _guard = runtime.enter();
            Endpoint::new(
                EndpointConfig::default(),
                Some(config),
                socket,
                Arc::new(TokioRuntime),
            )
            .map_err(QuicError::Bind)?
        };
        let local_addr = endpoint.local_addr().map_err(QuicError::Bind)?;
        runtime.spawn(accept_loop(endpoint.clone(), handler));
        log::info!("QUIC endpoint listening on {local_addr}");
        Ok(Self {
            endpoint,
            local_addr,
        })
    }

    /// The address the endpoint is bound to.
    #[must_use]
    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// Stops accepting and closes every connection.
    pub fn close(&self) {
        self.endpoint.close(VarInt::from_u32(0), b"server closed");
    }
}

impl Drop for QuicServer {
    fn drop(&mut self) {
        self.close();
    }
}

async fn accept_loop(endpoint: Endpoint, handler: Arc<dyn AcceptHandler>) {
    while let Some(incoming) = endpoint.accept().await {
        tokio::spawn(serve(incoming, handler.clone()));
    }
}

async fn serve(incoming: Incoming, handler: Arc<dyn AcceptHandler>) {
    let remote = incoming.remote_address();
    let connection = match incoming.await {
        Ok(connection) => connection,
        Err(error) => {
            log::debug!("QUIC handshake with {remote} failed: {error}");
            return;
        }
    };
    let (send, recv) =
        match tokio::time::timeout(STREAM_ACCEPT_TIMEOUT, connection.accept_bi()).await {
            Ok(Ok(streams)) => streams,
            Ok(Err(error)) => {
                log::debug!("{remote} closed before opening a stream: {error}");
                return;
            }
            Err(_) => {
                connection.close(VarInt::from_u32(REFUSED), b"no stream opened");
                return;
            }
        };

    let (handle, commands) = QuicConnection::new(remote);
    handle.attach(connection.clone());
    let Some(events) = handler.on_accept(handle.clone()) else {
        connection.close(VarInt::from_u32(REFUSED), b"connection refused");
        return;
    };
    handle
        .drive(connection, send, recv, commands, &*events)
        .await;
}
