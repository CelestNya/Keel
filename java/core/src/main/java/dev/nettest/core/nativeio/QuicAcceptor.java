package dev.nettest.core.nativeio;

/** Accepts connections on a QUIC server endpoint. Invoked on native I/O threads. */
public interface QuicAcceptor {
    /**
     * Called for every new connection.
     *
     * @param connection native connection handle; ownership passes to the implementation
     *                   (release it with {@code NativeBridge.quicFree}) unless {@code null}
     *                   is returned
     * @return the listener for the connection, or {@code null} to refuse it
     */
    QuicConnectionListener onAccept(long connection, String remoteHost, int remotePort);
}
