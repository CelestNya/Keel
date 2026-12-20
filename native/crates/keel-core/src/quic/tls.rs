//! TLS configuration for QUIC endpoints.

use std::sync::Arc;

use quinn::crypto::rustls::{QuicClientConfig, QuicServerConfig};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{CryptoProvider, verify_tls12_signature, verify_tls13_signature};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};

use super::{ALPN, FALLBACK_SERVER_NAME, QuicError, TransportSettings};

/// The *ring* provider is chosen over aws-lc-rs because it cross-compiles to every
/// launcher platform (including Android and musl) without a C/CMake toolchain. rustls
/// deprecates it only for lacking post-quantum key exchange, which is not a meaningful
/// threat for game traffic.
#[allow(deprecated)]
fn provider() -> Arc<CryptoProvider> {
    Arc::new(rustls::crypto::ring::default_provider())
}

fn config_error(error: impl std::fmt::Display) -> QuicError {
    QuicError::Config(error.to_string())
}

/// Builds a server configuration with a freshly generated self-signed certificate.
pub(super) fn server_config(
    settings: &TransportSettings,
) -> Result<quinn::ServerConfig, QuicError> {
    let certified = rcgen::generate_simple_self_signed(vec![FALLBACK_SERVER_NAME.to_owned()])
        .map_err(config_error)?;
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(
        certified.signing_key.serialize_der(),
    ));

    let mut tls = rustls::ServerConfig::builder_with_provider(provider())
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(config_error)?
        .with_no_client_auth()
        .with_single_cert(vec![certified.cert.der().clone()], key)
        .map_err(config_error)?;
    tls.alpn_protocols = vec![ALPN.to_vec()];
    // 0.5-RTT data would let a replayed ClientHello trigger server work; not worth it.
    tls.max_early_data_size = 0;

    let crypto = QuicServerConfig::try_from(tls).map_err(config_error)?;
    let mut config = quinn::ServerConfig::with_crypto(Arc::new(crypto));
    config
        .migration(true)
        .transport_config(settings.to_quinn()?);
    Ok(config)
}

/// Builds a client configuration.
pub(super) fn client_config(
    settings: &TransportSettings,
) -> Result<quinn::ClientConfig, QuicError> {
    let provider = provider();
    let mut tls = rustls::ClientConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(config_error)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(UnauthenticatedServer(provider)))
        .with_no_client_auth();
    tls.alpn_protocols = vec![ALPN.to_vec()];

    let crypto = QuicClientConfig::try_from(tls).map_err(config_error)?;
    let mut config = quinn::ClientConfig::new(Arc::new(crypto));
    config.transport_config(settings.to_quinn()?);
    Ok(config)
}

/// Accepts any server certificate while still verifying handshake signatures.
///
/// Minecraft servers have no PKI identity, so certificate validation is impossible.
/// The handshake signature check keeps the TLS session itself sound; peer identity is
/// established by Minecraft's login protocol on top.
#[derive(Debug)]
struct UnauthenticatedServer(Arc<CryptoProvider>);

impl ServerCertVerifier for UnauthenticatedServer {
    fn verify_server_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls12_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}
