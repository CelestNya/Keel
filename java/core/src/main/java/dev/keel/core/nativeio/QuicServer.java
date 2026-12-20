package dev.keel.core.nativeio;

import dev.keel.core.config.KeelConfig;

import java.net.InetAddress;

/** A native QUIC server endpoint. Closing it releases the UDP port and drops all connections. */
public final class QuicServer implements AutoCloseable {
    @FunctionalInterface
    public interface Acceptor {
        /**
         * Return a listener to take ownership of the connection, or null to refuse it.
         * Only accepted connections may be used and closed by the caller.
         */
        QuicConnectionListener accept(QuicConnection connection, String host, int port);
    }

    private long handle;
    private final int port;

    private QuicServer(long handle) throws NativeException {
        this.handle = handle;
        this.port = NativeBridge.quicServerPort(handle);
    }

    /**
     * Binds a UDP endpoint.
     *
     * @param address    local address, or {@code null} for all interfaces (dual-stack when possible)
     * @param port       UDP port, {@code 0} for an ephemeral one
     * @param congestion congestion controller name: {@code cubic}, {@code bbr} or {@code newreno}
     * @param acceptor   decides what to do with incoming connections
     */
    public static QuicServer bind(InetAddress address, int port, String congestion, Acceptor acceptor)
            throws NativeException {
        return bind(address, port, congestion, KeelConfig.DEFAULTS.resumeGraceSeconds(), acceptor);
    }

    public static QuicServer bind(InetAddress address, int port, String congestion, int graceSeconds,
                                  Acceptor acceptor) throws NativeException {
        String host = address == null ? "" : address.getHostAddress();
        return new QuicServer(NativeBridge.quicBind(host, port, congestionCode(congestion), graceSeconds,
                (handle, peer, peerPort) -> acceptor.accept(new QuicConnection(handle), peer, peerPort)));
    }

    /** The bound UDP port. */
    public int port() {
        return port;
    }

    @Override
    public synchronized void close() {
        long h = handle;
        handle = 0;
        NativeBridge.quicServerClose(h);
    }

    static int congestionCode(String name) {
        switch (name == null ? "" : name.toLowerCase(java.util.Locale.ROOT)) {
            case "bbr": return 1;
            case "newreno": return 2;
            default: return 0;
        }
    }
}
