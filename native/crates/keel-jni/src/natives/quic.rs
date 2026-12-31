//! Natives backing `dev.keel.core.nativeio.QuicServer` and `QuicConnection`.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV6};
use std::sync::Arc;
use std::time::Duration;

use bytes::Bytes;
use jni::JNIEnv;
use jni::objects::{JByteBuffer, JClass, JLongArray, JObject, JString};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean, jint, jlong};
use keel_core::quic::{self, Congestion, QuicConnection, QuicServer, TransportSettings};

use super::direct_slice;
use crate::callbacks::{JavaAcceptor, JavaConnectionListener};
use crate::error::{Error, Result, guard};
use crate::{handle, runtime};

/// Mirrors the explicit codes in Java `CongestionControl.nativeCode()`.
fn settings(congestion: jint, grace_seconds: jint) -> Result<TransportSettings> {
    let congestion = match congestion {
        0 => Congestion::Cubic,
        1 => Congestion::Bbr,
        2 => Congestion::NewReno,
        other => {
            return Err(Error::invalid(format!(
                "unknown congestion controller {other}"
            )));
        }
    };
    if !(0..=15).contains(&grace_seconds) {
        return Err(Error::invalid(
            "resume grace must be between 0 and 15 seconds",
        ));
    }
    Ok(TransportSettings {
        resume_grace: Duration::from_secs(grace_seconds.unsigned_abs().into()),
        congestion,
        ..TransportSettings::default()
    })
}

fn socket_addr(env: &mut JNIEnv<'_>, host: &JString<'_>, port: jint) -> Result<SocketAddr> {
    let host: String = env.get_string(host)?.into();
    parse_socket_addr(&host, port)
}

fn parse_socket_addr(host: &str, port: jint) -> Result<SocketAddr> {
    let port = u16::try_from(port).map_err(|_| Error::invalid(format!("invalid port {port}")))?;
    if host.is_empty() {
        return Ok(SocketAddr::new(IpAddr::V4(Ipv4Addr::UNSPECIFIED), port));
    }

    let (literal, bracketed) = match host.strip_prefix('[').and_then(|s| s.strip_suffix(']')) {
        Some(inner) => (inner, true),
        None => (host, false),
    };

    if let Some((ip_part, scope)) = literal.split_once('%') {
        if scope.is_empty()
            || scope != scope.trim()
            || scope.contains(['%', '[', ']'])
            || scope.bytes().any(|b| b.is_ascii_control())
        {
            return Err(Error::invalid(format!("not an IP literal: {host}")));
        }
        let ip: Ipv6Addr = ip_part
            .parse()
            .map_err(|_| Error::invalid(format!("not an IP literal: {host}")))?;
        let scope_id = if scope.bytes().all(|b| b.is_ascii_digit()) {
            scope
                .parse::<u32>()
                .map_err(|_| Error::invalid(format!("invalid IPv6 scope id: {host}")))?
        } else {
            // Non-numeric zone IDs (such as interface names) cannot be mapped without OS lookups;
            // Java normalizes scoped Inet6Address instances to their numeric scope ID before JNI.
            0
        };
        let scope_id = if ip.is_unspecified() { 0 } else { scope_id };
        return Ok(SocketAddr::V6(SocketAddrV6::new(ip, port, 0, scope_id)));
    }

    if bracketed {
        let ip: Ipv6Addr = literal
            .parse()
            .map_err(|_| Error::invalid(format!("not an IP literal: {host}")))?;
        return Ok(SocketAddr::V6(SocketAddrV6::new(ip, port, 0, 0)));
    }

    let ip: IpAddr = literal
        .parse()
        .map_err(|_| Error::invalid(format!("not an IP literal: {host}")))?;
    Ok(SocketAddr::new(ip, port))
}

/// # Safety
/// `handle` must be a live connection handle.
unsafe fn connection<'a>(handle: jlong) -> Result<&'a Arc<QuicConnection>> {
    // SAFETY: forwarded from the caller.
    unsafe { handle::as_ref::<Arc<QuicConnection>>(handle) }
}

pub(super) extern "system" fn bind(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    host: JString<'_>,
    port: jint,
    congestion: jint,
    grace_seconds: jint,
    acceptor: JObject<'_>,
) -> jlong {
    guard(&mut env, |env| {
        let addr = socket_addr(env, &host, port)?;
        let acceptor = Arc::new(JavaAcceptor::new(env, &acceptor)?);
        let server = QuicServer::bind(
            runtime::handle()?,
            addr,
            &settings(congestion, grace_seconds)?,
            acceptor,
        )?;
        Ok(handle::into_raw(server))
    })
}

pub(super) extern "system" fn server_port(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jint {
    guard(&mut env, |_| {
        // SAFETY: Java only passes live server handles.
        let server = unsafe { handle::as_ref::<QuicServer>(handle)? };
        Ok(jint::from(server.local_addr().port()))
    })
}

pub(super) extern "system" fn server_close(_env: JNIEnv<'_>, _class: JClass<'_>, handle: jlong) {
    // SAFETY: Java frees each server handle exactly once. Dropping closes the endpoint.
    unsafe { handle::drop_raw::<QuicServer>(handle) };
}

pub(super) extern "system" fn connect(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    host: JString<'_>,
    port: jint,
    server_name: JString<'_>,
    congestion: jint,
    timeout_millis: jint,
    grace_seconds: jint,
    listener: JObject<'_>,
) -> jlong {
    guard(&mut env, |env| {
        let remote = socket_addr(env, &host, port)?;
        let server_name: String = env.get_string(&server_name)?.into();
        let listener = Arc::new(JavaConnectionListener::new(env, &listener)?);
        let timeout = Duration::from_millis(u64::try_from(timeout_millis).unwrap_or(0));
        let connection = quic::connect(
            runtime::handle()?,
            remote,
            &server_name,
            &settings(congestion, grace_seconds)?,
            timeout,
            listener,
        )?;
        Ok(handle::into_raw(connection))
    })
}

pub(super) extern "system" fn send(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    src: JByteBuffer<'_>,
    offset: jint,
    length: jint,
) -> jboolean {
    guard(&mut env, |env| {
        // SAFETY: Java only passes live connection handles.
        let connection = unsafe { connection(handle)? };
        let data = Bytes::copy_from_slice(direct_slice(env, &src, offset, length)?);
        Ok(jboolean::from(connection.send_with_pressure(data)?))
    })
}

/// Keep encoded bytes in Rust when no Java stream cipher needs to inspect them.
pub(super) extern "system" fn write_session(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    session: jlong,
    src: JByteBuffer<'_>,
    offset: jint,
    length: jint,
    terrain: jboolean,
) -> jint {
    guard(&mut env, |env| {
        // SAFETY: Java holds the connection monitor and confines the separate
        // session handle to the owning channel's event loop until this returns.
        let connection = unsafe { connection(handle)? };
        // SAFETY: the session is live and exclusively owned by this event loop.
        let session = unsafe { handle::as_mut::<keel_core::session::Session>(session)? };
        if terrain != 0 {
            session.set_bandwidth_limited(true);
        }
        session.write(direct_slice(env, &src, offset, length)?)?;
        let wire = session.wire();
        let n = wire.len();
        if n == 0 {
            return Ok(0);
        }
        // Copy only the live prefix. Moving the backing Vec could pin a large
        // login allocation in the recovery queue for each small play write.
        let bytes = Bytes::copy_from_slice(wire.as_slice());
        wire.consume(n);
        let paused = connection.send_with_pressure(bytes)?;
        let size = super::to_jint(n);
        Ok(if paused { -size } else { size })
    })
}

pub(super) extern "system" fn close(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    code: jint,
    reason: JString<'_>,
) {
    guard(&mut env, |env| {
        // SAFETY: Java only passes live connection handles.
        let connection = unsafe { connection(handle)? };
        let reason: String = env.get_string(&reason)?.into();
        connection.close(code.unsigned_abs(), &reason);
        Ok(())
    });
}

/// Fills `out` and returns `true`, or returns `false` before the handshake completed.
pub(super) extern "system" fn stats(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    out: JLongArray<'_>,
) -> jboolean {
    guard(&mut env, |env| {
        // SAFETY: Java only passes live connection handles.
        let connection = unsafe { connection(handle)? };
        let Some(stats) = connection.stats() else {
            return Ok(JNI_FALSE);
        };
        let micros = |duration: Duration| u64::try_from(duration.as_micros()).unwrap_or(u64::MAX);
        // Order mirrors the indices in `dev.keel.core.nativeio.QuicStats`.
        let values = [
            micros(stats.rtt),
            micros(stats.min_rtt),
            stats.congestion_window,
            stats.congestion_events,
            stats.sent_packets,
            stats.lost_packets,
            stats.lost_bytes,
            stats.udp_tx_bytes,
            stats.udp_rx_bytes,
            u64::from(stats.mtu),
            stats.resumptions,
            u64::from(stats.recovering),
            connection.queued_bytes() as u64,
            stats.udp_datagrams,
        ]
        .map(|value| jlong::try_from(value).unwrap_or(jlong::MAX));
        env.set_long_array_region(&out, 0, &values)?;
        Ok(JNI_TRUE)
    })
}

pub(super) extern "system" fn free(_env: JNIEnv<'_>, _class: JClass<'_>, handle: jlong) {
    // SAFETY: Java frees each connection handle exactly once.
    unsafe { handle::drop_raw::<Arc<QuicConnection>>(handle) };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_ipv4_and_unscoped_ipv6_literals() {
        assert_eq!(
            parse_socket_addr("", 25565).unwrap(),
            SocketAddr::new(IpAddr::V4(Ipv4Addr::UNSPECIFIED), 25565)
        );
        assert_eq!(
            parse_socket_addr("0.0.0.0", 24724).unwrap(),
            SocketAddr::new(IpAddr::V4(Ipv4Addr::UNSPECIFIED), 24724)
        );
        assert_eq!(
            parse_socket_addr("127.0.0.1", 25565).unwrap(),
            SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 25565)
        );
        assert_eq!(
            parse_socket_addr("::", 24724).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 24724, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("::1", 25565).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::LOCALHOST, 25565, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("[::1]", 25565).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::LOCALHOST, 25565, 0, 0))
        );
    }

    #[test]
    fn parses_scoped_ipv6_literals() {
        assert_eq!(
            parse_socket_addr("0:0:0:0:0:0:0:0%0", 24724).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 24724, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("::%0", 38525).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 38525, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("[::%0]", 38525).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 38525, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("0:0:0:0:0:0:0:0%2", 24724).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 24724, 0, 0))
        );
        let link_local: Ipv6Addr = "fe80::1".parse().unwrap();
        assert_eq!(
            parse_socket_addr("fe80::1%2", 25565).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(link_local, 25565, 0, 2))
        );
        assert_eq!(
            parse_socket_addr("fe80::1%eth0", 25565).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(link_local, 25565, 0, 0))
        );
        assert_eq!(
            parse_socket_addr("[fe80::1%eth0]", 25565).unwrap(),
            SocketAddr::V6(SocketAddrV6::new(link_local, 25565, 0, 0))
        );
    }

    #[test]
    fn rejects_invalid_hosts_and_ports() {
        for invalid in [
            "example.invalid",
            "127.0.0.1%0",
            "fe80::1%",
            "fe80::1% ",
            "fe80::1%eth0%0",
            "fe80::1%eth0]",
            "fe80::1%4294967296",
            "[127.0.0.1]",
            "[::1",
            "::1]",
        ] {
            assert!(
                parse_socket_addr(invalid, 25565).is_err(),
                "expected error for host {invalid:?}"
            );
        }
        assert!(parse_socket_addr("127.0.0.1", -1).is_err());
        assert!(parse_socket_addr("127.0.0.1", 65536).is_err());
    }
}
