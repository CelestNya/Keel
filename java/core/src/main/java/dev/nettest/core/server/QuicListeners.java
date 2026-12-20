package dev.nettest.core.server;

import dev.nettest.core.config.NetTestConfig;
import dev.nettest.core.log.NetTestLog;
import dev.nettest.core.nativeio.NativeException;
import dev.nettest.core.nativeio.NativeLibrary;
import dev.nettest.core.nativeio.QuicServer;

import java.net.InetAddress;

/**
 * Opens the QUIC endpoint that accompanies Minecraft's TCP listener.
 *
 * <p>Failures never propagate: the TCP listener must keep working even if UDP is
 * unavailable, the port is taken, or the native library did not load.
 */
public final class QuicListeners {
    private QuicListeners() {
    }

    /**
     * Binds QUIC next to a TCP listener.
     *
     * @param address the TCP listener's address, {@code null} for all interfaces
     * @param tcpPort the TCP listener's port
     * @return the endpoint, or {@code null} if QUIC is disabled or could not be bound
     */
    public static QuicServer open(NetTestConfig config, InetAddress address, int tcpPort,
                                  QuicServer.Acceptor acceptor) {
        if (!config.quicEnabled() || !NativeLibrary.isAvailable()) {
            return null;
        }
        int port = config.quicPort() != 0 ? config.quicPort() : tcpPort;
        try {
            QuicServer server = QuicServer.bind(address, port, config.congestion(), acceptor);
            NetTestLog.info("QUIC listening on udp/" + server.port());
            return server;
        } catch (NativeException e) {
            NetTestLog.warn("Could not bind QUIC on udp/" + port + ", clients will use TCP: " + e.getMessage());
            return null;
        }
    }
}
