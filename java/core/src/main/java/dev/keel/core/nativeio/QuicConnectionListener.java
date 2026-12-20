package dev.keel.core.nativeio;

import java.nio.ByteBuffer;

/**
 * Receives events for one QUIC connection.
 *
 * <p>Methods are invoked on native I/O threads and must return quickly. Implementations
 * must not throw.
 */
public interface QuicConnectionListener {
    /** The client finished the handshake and opened its stream. */
    void onConnected();

    /**
     * Bytes arrived on the stream.
     *
     * @param data a direct buffer backed by native memory; valid only during this call
     *             and must not be modified or retained
     */
    void onData(ByteBuffer data);

    /** A pressure-marked write has drained into the QUIC send window. */
    default void onWritable() {}

    /** The connection ended. Called exactly once. */
    void onClosed(String reason);
}
