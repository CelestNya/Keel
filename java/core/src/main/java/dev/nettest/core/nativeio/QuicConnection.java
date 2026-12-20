package dev.nettest.core.nativeio;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/** Owns one native connection reference. Callbacks may outlive close(). */
public final class QuicConnection implements AutoCloseable {
    private long handle;

    QuicConnection(long handle) {
        this.handle = handle;
    }

    public static QuicConnection connect(InetSocketAddress remote, String congestion, int timeoutMillis,
                                         QuicConnectionListener listener) throws NativeException {
        return new QuicConnection(NativeBridge.quicConnect(remote.getAddress().getHostAddress(), remote.getPort(),
                "nettest.invalid", QuicServer.congestionCode(congestion), timeoutMillis, listener));
    }

    public synchronized void send(ByteBuffer bytes) throws NativeException {
        if (handle == 0) {
            throw new IllegalStateException("connection is closed");
        }
        NativeBridge.quicSend(handle, bytes, bytes.position(), bytes.remaining());
    }

    @Override
    public synchronized void close() throws NativeException {
        if (handle != 0) {
            long h = handle;
            handle = 0;
            try {
                NativeBridge.quicClose(h, 0, "");
            } finally {
                NativeBridge.quicFree(h);
            }
        }
    }
}
