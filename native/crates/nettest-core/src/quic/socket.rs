//! UDP socket creation.

use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, UdpSocket};

use socket2::{Domain, Protocol, Socket, Type};

/// Binds a UDP socket for a server endpoint.
///
/// An unspecified IPv6 address is bound dual-stack so that one socket serves both
/// address families, mirroring how Netty binds Minecraft's TCP listener. If IPv6 is
/// unavailable the socket falls back to IPv4.
pub(super) fn bind_server(addr: SocketAddr) -> std::io::Result<UdpSocket> {
    if addr.ip().is_unspecified() {
        let v6 = SocketAddr::new(Ipv6Addr::UNSPECIFIED.into(), addr.port());
        if let Ok(socket) = bind(v6, true) {
            return Ok(socket);
        }
        return bind(
            SocketAddr::new(Ipv4Addr::UNSPECIFIED.into(), addr.port()),
            false,
        );
    }
    bind(addr, false)
}

/// Binds an ephemeral UDP socket suitable for reaching `remote`.
pub(super) fn bind_client(remote: SocketAddr) -> std::io::Result<UdpSocket> {
    let local = match remote {
        SocketAddr::V4(_) => SocketAddr::new(Ipv4Addr::UNSPECIFIED.into(), 0),
        SocketAddr::V6(_) => SocketAddr::new(Ipv6Addr::UNSPECIFIED.into(), 0),
    };
    bind(local, false)
}

fn bind(addr: SocketAddr, dual_stack: bool) -> std::io::Result<UdpSocket> {
    let socket = Socket::new(Domain::for_address(addr), Type::DGRAM, Some(Protocol::UDP))?;
    if addr.is_ipv6() {
        socket.set_only_v6(!dual_stack)?;
    }
    socket.bind(&addr.into())?;
    Ok(socket.into())
}
