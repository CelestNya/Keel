//! Current path gauges and monotonic counters across physical QUIC connections.

use std::time::Duration;

/// A snapshot of transport statistics.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct ConnectionStats {
    /// Successful replacements of the initial transport.
    pub resumptions: u64,
    /// True while waiting for a replacement transport.
    pub recovering: bool,
    /// Smoothed round-trip time.
    pub rtt: Duration,
    /// Lowest round-trip time observed, ignoring the peer's ACK delay.
    pub min_rtt: Duration,
    /// Current congestion window in bytes.
    pub congestion_window: u64,
    /// Times the congestion controller reacted to loss or ECN marks.
    pub congestion_events: u64,
    /// Packets sent so far.
    pub sent_packets: u64,
    /// Packets declared lost so far, excluding MTU probes.
    pub lost_packets: u64,
    /// Bytes in packets declared lost so far, excluding MTU probes.
    pub lost_bytes: u64,
    /// UDP payload bytes sent, including QUIC overhead and retransmissions.
    pub udp_tx_bytes: u64,
    /// UDP payload bytes received.
    pub udp_rx_bytes: u64,
    /// UDP datagrams in both directions, counting GSO segments separately.
    pub udp_datagrams: u64,
    /// Largest UDP payload the path currently supports.
    pub mtu: u16,
}

#[derive(Debug, Default)]
pub(super) struct Paths {
    current: Option<quinn::Connection>,
    prior: ConnectionStats,
}

impl Paths {
    pub(super) fn remote(&self) -> Option<std::net::SocketAddr> {
        self.current.as_ref().map(quinn::Connection::remote_address)
    }

    pub(super) fn attach(&mut self, connection: quinn::Connection) {
        if let Some(snapshot) = self.snapshot() {
            self.prior = snapshot;
            self.prior.resumptions += 1;
            self.prior.recovering = false;
        }
        self.current = Some(connection);
    }

    pub(super) fn suspend(&mut self) {
        self.prior.recovering = true;
    }

    pub(super) fn snapshot(&self) -> Option<ConnectionStats> {
        let connection = self.current.as_ref()?;
        let stats = connection.stats();
        let old = self.prior;
        Some(ConnectionStats {
            rtt: connection.rtt(),
            min_rtt: stats.path.min_rtt,
            congestion_window: stats.path.cwnd,
            congestion_events: old.congestion_events + stats.path.congestion_events,
            sent_packets: old.sent_packets + stats.path.sent_packets,
            lost_packets: old.lost_packets + stats.path.lost_packets,
            lost_bytes: old.lost_bytes + stats.path.lost_bytes,
            udp_tx_bytes: old.udp_tx_bytes + stats.udp_tx.bytes,
            udp_rx_bytes: old.udp_rx_bytes + stats.udp_rx.bytes,
            udp_datagrams: old.udp_datagrams + stats.udp_tx.datagrams + stats.udp_rx.datagrams,
            mtu: stats.path.current_mtu,
            ..old
        })
    }
}
