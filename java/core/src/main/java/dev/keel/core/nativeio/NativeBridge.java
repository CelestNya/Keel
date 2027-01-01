package dev.keel.core.nativeio;

import dev.keel.core.log.LogLevel;
import dev.keel.core.log.KeelLog;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;

/**
 * Raw native entry points, registered by {@code JNI_OnLoad} in {@code keel-jni}.
 *
 * <p>Signatures must stay in sync with {@code native/crates/keel-jni/src/natives/mod.rs}.
 * Handles are opaque pointers owned by the caller and must be freed exactly once. All
 * {@code ByteBuffer} arguments must be direct. Prefer the typed wrappers in this package.
 */
final class NativeBridge {
    private NativeBridge() {
    }

    static native String nativeVersion();

    static native byte[] tcpIdentity() throws NativeException;

    static native void initialize(int logLevel, int ioThreads) throws NativeException;

    static native int gridTransform(ByteBuffer scratch, int length, int bits, boolean light, boolean decode)
            throws NativeException;

    static native long sessionCreate(boolean server, int algorithm, int level, int windowLog, int maxPeerWindowLog,
                                     int capabilities)
            throws NativeException;

    static native int sessionWrite(long session, ByteBuffer src, int offset, int length) throws NativeException;

    static native void sessionSetBandwidthLimited(long session, boolean limited) throws NativeException;

    static native int sessionRead(long session, ByteBuffer src, int offset, int length) throws NativeException;

    static native int sessionReadChunk(long session, ByteBuffer src, int offset, int length) throws NativeException;

    static native int sessionCapabilities(long session) throws NativeException;

    static native boolean sessionPeerAccepted(long session) throws NativeException;

    static native int sessionPendingWire(long session) throws NativeException;

    static native int sessionPendingApp(long session) throws NativeException;

    static native int sessionDrainWire(long session, ByteBuffer dst, int offset, int length) throws NativeException;

    static native int sessionDrainApp(long session, ByteBuffer dst, int offset, int length) throws NativeException;

    static native void sessionStats(long session, long[] out) throws NativeException;

    static native void sessionFree(long session);

    static native long quicBind(String host, int port, int congestion, int graceSeconds,
                                QuicAcceptor acceptor) throws NativeException;

    static native int quicServerPort(long server) throws NativeException;

    static native void quicServerClose(long server);

    static native long quicConnect(String host, int port, String serverName, int congestion, int timeoutMillis,
                                   int graceSeconds, QuicConnectionListener listener) throws NativeException;

    static native boolean quicSend(long connection, ByteBuffer src, int offset, int length) throws NativeException;

    static native int quicWriteSession(long connection, long session, ByteBuffer src, int offset, int length,
                                       boolean terrain) throws NativeException;

    static native void quicClose(long connection, int code, String reason) throws NativeException;

    static native boolean quicStats(long connection, long[] out) throws NativeException;

    static native void quicFree(long connection);

    /**
     * Formats an {@link InetAddress} as an IP literal accepted by {@code keel-jni}.
     *
     * <p>Netty's native transports construct IPv6 addresses with an explicit scope ID
     * (including {@code 0} for wildcard and global addresses), causing
     * {@link InetAddress#getHostAddress()} to append {@code %0} or {@code %<ifname>}.
     * Drop zero or wildcard scopes and normalize non-zero IPv6 scopes to their numeric
     * interface index.
     */
    static String hostLiteral(InetAddress address) {
        String host = address.getHostAddress();
        int scope = host.indexOf('%');
        if (scope < 0) {
            return host;
        }
        String ip = host.substring(0, scope);
        if (address instanceof Inet6Address) {
            int scopeId = ((Inet6Address) address).getScopeId();
            if (scopeId > 0 && !address.isAnyLocalAddress()) {
                return ip + "%" + scopeId;
            }
        }
        return ip;
    }

    /** Called from native code for every Rust log record. */
    @SuppressWarnings("unused")
    private static void log(int level, String target, String message) {
        KeelLog.log(LogLevel.fromCode(level), target, message, null);
    }
}
