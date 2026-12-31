package dev.keel.core.nativeio;

import dev.keel.core.config.CongestionControl;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/** Owns one native connection reference. Callbacks may outlive close(). */
public final class QuicConnection implements AutoCloseable {
    // Writes are serialized on this connection. Statistics only borrow the shared
    // native Arc, so they can run during compression. Close takes both locks in order.
    private final Object statsLock = new Object();
    private long handle;

    QuicConnection(long handle) {
        this.handle = handle;
    }

    public static QuicConnection connect(InetSocketAddress remote, String congestion, int timeoutMillis,
                                         int graceSeconds, QuicConnectionListener listener) throws NativeException {
        int code = CongestionControl.fromName(congestion).nativeCode();
        String host = NativeBridge.hostLiteral(remote.getAddress());
        return new QuicConnection(NativeBridge.quicConnect(host, remote.getPort(),
                "keel.invalid", code, timeoutMillis, graceSeconds, listener));
    }

    /** Returns true when the producer should pause until onWritable or close. */
    public synchronized boolean send(ByteBuffer bytes) throws NativeException {
        if (handle == 0) {
            throw new IllegalStateException("connection is closed");
        }
        return NativeBridge.quicSend(handle, bytes, bytes.position(), bytes.remaining());
    }

    /** Event loop only. Negative results signal backpressure; magnitude is the stream byte count. */
    public synchronized int writeSession(NativeSession session, ByteBuffer bytes, boolean terrain) throws NativeException {
        if (handle == 0) throw new IllegalStateException("connection is closed");
        return NativeBridge.quicWriteSession(handle, session.handle(), bytes, bytes.position(), bytes.remaining(), terrain);
    }

    /** Current transport statistics, or {@code null} before the handshake or after close. */
    public QuicStats stats() throws NativeException {
        synchronized (statsLock) {
            return handle == 0 ? null : QuicStats.read(handle);
        }
    }

    @Override
    public synchronized void close() throws NativeException {
        long h;
        synchronized (statsLock) {
            h = handle;
            handle = 0;
        }
        if (h == 0) return;
        try {
            NativeBridge.quicClose(h, 0, "");
        } finally {
            NativeBridge.quicFree(h);
        }
    }
}
