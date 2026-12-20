package dev.nettest.netty;

/**
 * Packet and byte counts of one packet type on one connection.
 *
 * <p>Only the channel's event loop writes; other threads may read slightly stale values.
 */
public final class PacketCounter {
    private final String type;
    private volatile long sentPackets;
    private volatile long sentBytes;
    private volatile long receivedPackets;
    private volatile long receivedBytes;

    PacketCounter(String type) {
        this.type = type;
    }

    void record(boolean sent, int bytes) {
        if (sent) {
            sentPackets++;
            sentBytes += bytes;
        } else {
            receivedPackets++;
            receivedBytes += bytes;
        }
    }

    /** Packet type name, e.g. {@code level_chunk_with_light}. */
    public String type() {
        return type;
    }

    public long sentPackets() {
        return sentPackets;
    }

    /** Uncompressed bytes (packet id and payload, without length prefix). */
    public long sentBytes() {
        return sentBytes;
    }

    public long receivedPackets() {
        return receivedPackets;
    }

    /** Uncompressed bytes (packet id and payload, without length prefix). */
    public long receivedBytes() {
        return receivedBytes;
    }
}
