package dev.keel.netty;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;

/** Estimates IP traffic at the client. Stream counters remain independent of this model. */
final class NetworkTraffic {
    private final int ipHeader;
    private final int mss;
    private final boolean immediateAck;
    private final Segments rx = new Segments(), tx = new Segments();
    final VanillaSegments vanillaRx, vanillaTx;

    NetworkTraffic(SocketAddress peer) {
        this(peer, System.getProperty("os.name", "").startsWith("Windows"));
    }

    NetworkTraffic(SocketAddress peer, boolean windows) {
        InetAddress address = peer instanceof InetSocketAddress ? ((InetSocketAddress) peer).getAddress() : null;
        ipHeader = address instanceof Inet6Address ? 40 : 20;
        // Windows uses the local TCP path even when the player joins via
        // the same machine's LAN or temporary IPv6 address.
        immediateAck = windows && isLocalAddress(address);
        mss = (immediateAck ? 65535 : 1500) - ipHeader - 20;
        vanillaRx = new VanillaSegments(mss);
        vanillaTx = new VanillaSegments(mss);
    }

    // Resolve once per client connection. A private address or matching
    // subnet alone says nothing about whether the peer is on this host.
    private static boolean isLocalAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isMulticastAddress()) return false;
        if (address.isLoopbackAddress()) return true;
        try {
            NetworkInterface owner = NetworkInterface.getByInetAddress(address);
            if (owner == null) return false;
            int scope = address instanceof Inet6Address ? ((Inet6Address) address).getScopeId() : 0;
            return scope == 0 || scope == owner.getIndex();
        } catch (SocketException | SecurityException unavailable) {
            // A failed HUD lookup must not prevent the client from connecting.
            return false;
        }
    }

    String family() { return ipHeader == 40 ? "IPv6" : "IPv4"; }

    // Only the actual TCP stream uses socket read/flush boundaries.
    void readComplete(long tcpBytes) { rx.finish(tcpBytes, mss); }

    void flush(long tcpBytes) { tx.finish(tcpBytes, mss); }

    long tcpBytes(long received, long sent) {
        return received + sent + headers(rx.data(received, mss)) + headers(tx.data(sent, mss));
    }

    long vanillaBytes(long received, long sent) {
        return received + sent + headers(vanillaRx.count()) + headers(vanillaTx.count());
    }

    private long headers(long data) {
        long acks = immediateAck ? data : (data + 1) / 2;
        return (data + acks) * (ipHeader + 20);
    }

    long quicBytes(long udpPayload, long datagrams) {
        // Quinn already counts QUIC framing, ACKs, probes and retransmissions.
        return udpPayload + datagrams * (ipHeader + 8);
    }

    private static final class Segments {
        private long previous;
        private volatile long unused;

        // Only the event loop updates this counter. Account for the unused
        // tail of each batch so separate small writes cannot share a segment.
        void finish(long total, int mss) {
            long size = total - previous;
            if (size <= 0) return;
            previous = total;
            long tail = size % mss;
            if (tail != 0) unused += mss - tail;
        }

        long data(long total, int mss) {
            return (total + unused + mss - 1) / mss;
        }
    }
}
