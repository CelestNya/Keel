package dev.nettest.netty;

import io.netty.buffer.ByteBuf;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Records uncompressed Minecraft packets and batch boundaries for offline analysis.
 *
 * <p>The format is read by {@code nettest-tools} ({@code native/crates/nettest-tools/src/trace.rs}).
 * Not thread-safe: confine each writer to the channel's event loop.
 *
 * <pre>
 * Trace  := magic "NTTRACE\0" | version:u16 | side:u8 | startMillis:i64 | Record*
 * Record := 0x01 typeId:VarInt nameLen:VarInt name     defines a packet type name
 *         | 0x02 time typeId:VarInt len:VarInt bytes   packet sent (packet id + payload)
 *         | 0x03 time typeId:VarInt len:VarInt bytes   packet received
 *         | 0x04 time                                  outbound flush
 *         | 0x05 time                                  end of an inbound read batch
 * time   := microseconds since the start, unsigned LEB128 (up to 10 bytes)
 * </pre>
 *
 * Integers in the header are big-endian.
 */
public final class TraceWriter implements Closeable {
    static final byte[] MAGIC = {'N', 'T', 'T', 'R', 'A', 'C', 'E', 0};
    static final int VERSION = 1;
    private static final int DEFINE = 1;
    private static final int SENT = 2;
    private static final int RECEIVED = 3;
    private static final int FLUSH = 4;
    private static final int READ = 5;

    private final OutputStream out;
    private final LongSupplier nanoClock;
    private final long startNanos;
    private final Map<String, Integer> typeIds = new HashMap<>();
    private long bytesWritten;

    /**
     * @param out         destination; closed together with the writer
     * @param server      whether the recording side is the server
     * @param startMillis wall-clock time of the start, stored for reference
     * @param nanoClock   monotonic clock used for record timestamps
     */
    public TraceWriter(OutputStream out, boolean server, long startMillis, LongSupplier nanoClock) throws IOException {
        this.out = new BufferedOutputStream(out, 64 * 1024);
        this.nanoClock = nanoClock;
        this.startNanos = nanoClock.getAsLong();
        write(MAGIC, 0, MAGIC.length);
        writeByte(VERSION >>> 8);
        writeByte(VERSION);
        writeByte(server ? 1 : 0);
        for (int shift = 56; shift >= 0; shift -= 8) {
            writeByte((int) (startMillis >>> shift));
        }
    }

    /** Records one packet: {@code length} bytes of {@code buf} starting at {@code index}. */
    public void packet(boolean sent, String type, ByteBuf buf, int index, int length) throws IOException {
        int id = typeId(type);
        writeByte(sent ? SENT : RECEIVED);
        writeTime();
        writeVarLong(id);
        writeVarLong(length);
        buf.getBytes(index, out, length);
        bytesWritten += length;
    }

    /** Marks the end of an outbound batch. */
    public void flush() throws IOException {
        writeByte(FLUSH);
        writeTime();
    }

    /** Marks the end of an inbound read batch. */
    public void readComplete() throws IOException {
        writeByte(READ);
        writeTime();
    }

    /** Bytes written so far, including buffered ones. */
    public long bytesWritten() {
        return bytesWritten;
    }

    @Override
    public void close() throws IOException {
        out.close();
    }

    private int typeId(String type) throws IOException {
        Integer known = typeIds.get(type);
        if (known != null) {
            return known;
        }
        int id = typeIds.size();
        typeIds.put(type, id);
        byte[] name = type.getBytes(StandardCharsets.UTF_8);
        writeByte(DEFINE);
        writeVarLong(id);
        writeVarLong(name.length);
        write(name, 0, name.length);
        return id;
    }

    private void writeTime() throws IOException {
        writeVarLong(Math.max(0, (nanoClock.getAsLong() - startNanos) / 1000));
    }

    private void writeVarLong(long value) throws IOException {
        while ((value & ~0x7FL) != 0) {
            writeByte((int) (value & 0x7F) | 0x80);
            value >>>= 7;
        }
        writeByte((int) value);
    }

    private void writeByte(int value) throws IOException {
        out.write(value);
        bytesWritten++;
    }

    private void write(byte[] bytes, int offset, int length) throws IOException {
        out.write(bytes, offset, length);
        bytesWritten += length;
    }
}
