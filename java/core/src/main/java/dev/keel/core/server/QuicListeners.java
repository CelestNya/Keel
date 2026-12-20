package dev.keel.core.server;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeException;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicServer;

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
    public static QuicServer open(KeelConfig config, InetAddress address, int tcpPort,
                                  QuicServer.Acceptor acceptor) {
        if (!config.quicEnabled() || !NativeLibrary.isAvailable()) {
            return null;
        }
        int port = config.quicPort() != 0 ? config.quicPort() : tcpPort;
        try {
            QuicServer server = QuicServer.bind(address, port, config.congestion(), config.resumeGraceSeconds(), acceptor);
            KeelLog.info("QUIC listening on udp/" + server.port());
            return server;
        } catch (NativeException e) {
            KeelLog.warn("Could not bind QUIC on udp/" + port + ", clients will use TCP: " + e.getMessage());
            return null;
        }
    }
}
