package dev.keel.core.nativeio;

/** An immutable snapshot of one QUIC connection's transport statistics. */
public final class QuicStats {
    /** Number of values written by {@code NativeBridge.quicStats}. */
    private static final int FIELDS = 14;

    private final long[] values;

    private QuicStats(long[] values) {
        this.values = values;
    }

    /** The caller holds the statistics lock against connection close. Only this snapshot owns the filled array. */
    static QuicStats read(long handle) throws NativeException {
        long[] values = new long[FIELDS];
        return NativeBridge.quicStats(handle, values) ? new QuicStats(values) : null;
    }

    /** Smoothed round-trip time in microseconds. */
    public long rttMicros() {
        return values[0];
    }

    /** Lowest observed round-trip time in microseconds, ignoring the peer's ACK delay. */
    public long minRttMicros() {
        return values[1];
    }

    /** Current congestion window in bytes. */
    public long congestionWindow() {
        return values[2];
    }

    /** Times the congestion controller reacted to loss or ECN marks. */
    public long congestionEvents() {
        return values[3];
    }

    /** QUIC packets sent so far. */
    public long sentPackets() {
        return values[4];
    }

    /** QUIC packets declared lost so far, excluding MTU probes. */
    public long lostPackets() {
        return values[5];
    }

    /** Bytes in packets declared lost so far, excluding MTU probes. */
    public long lostBytes() {
        return values[6];
    }

    /** UDP payload bytes sent, including QUIC overhead and retransmissions. */
    public long udpBytesSent() {
        return values[7];
    }

    /** UDP payload bytes received. */
    public long udpBytesReceived() {
        return values[8];
    }

    /** Largest UDP payload the path currently supports. */
    public int mtu() {
        return (int) values[9];
    }

    /** Number of replacement QUIC connections attached to this session. */
    public long resumptions() {
        return values[10];
    }

    /** Whether the logical session is waiting for a replacement connection. */
    public boolean recovering() {
        return values[11] != 0;
    }

    /** Bytes charged to native writes not yet fully handed to Quinn. */
    public long queuedBytes() { return values[12]; }

    /** UDP datagrams sent and received, including earlier paths after recovery. */
    public long udpDatagrams() { return values[13]; }

    /** Fraction of sent packets that were declared lost, between 0 and 1. */
    public double lossRate() {
        return sentPackets() == 0 ? 0 : (double) lostPackets() / sentPackets();
    }
}
