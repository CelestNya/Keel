package dev.keel.netty.play;

import io.netty.buffer.ByteBuf;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Connection-local exact prefixes: packet ID, one-byte UTF length and channel name. */
final class PayloadIndex {
    static final int SLOTS = 256;
    static final int MAX_BODY = 64;
    private final Map<ByteBuffer, Entry> ids = new HashMap<>();
    private Entry previous;
    private long unpredictable;
    private int samples;
    private boolean diverse;

    private static final class Entry {
        final int slot;
        Entry successor;
        boolean defined;

        Entry(int slot) {
            this.slot = slot;
        }
    }

    static int prefixLength(ByteBuf packet) {
        int start = packet.readerIndex();
        int size = packet.readableBytes();
        if (size < 10 || size > 129 + MAX_BODY || packet.getByte(start) < 0) return 0;
        int length = packet.getUnsignedByte(start + 1) + 2;
        return length >= 10 && length <= 129 && length <= size && size - length <= MAX_BODY ? length : 0;
    }

    void encode(ByteBuf packet) {
        int length = prefixLength(packet);
        if (length == 0) return;
        int start = packet.readerIndex();
        ByteBuffer key = packet.nioBuffer(start, length);
        Entry entry = ids.get(key);
        if (entry == null) {
            if (ids.size() == SLOTS) return;
            entry = new Entry(ids.size());
            byte[] copy = new byte[length];
            packet.getBytes(start, copy);
            ids.put(ByteBuffer.wrap(copy), entry);
        }
        // Regular sequences already compress well. Count distinct channels whose
        // successor changed; bitmap collisions only make admission stricter.
        if (previous != null) {
            if (previous.successor != null && previous.successor != entry) {
                unpredictable |= 1L << (previous.slot & 63);
            }
            previous.successor = entry;
        }
        previous = entry;
        if (++samples == 32) {
            diverse = Long.bitCount(unpredictable) >= 8;
            samples = 0;
            unpredictable = 0;
        }
        if (!diverse || entry.successor == null) return;
        if (!entry.defined) {
            if (packet.maxWritableBytes() < 2) return;
            packet.ensureWritable(2);
            for (int i = packet.writerIndex() - 1; i >= start; i--) packet.setByte(i + 2, packet.getByte(i));
            packet.writerIndex(packet.writerIndex() + 2).setByte(start, PlayCompression.DEFINE);
            entry.defined = true;
        } else {
            int end = packet.writerIndex() - length + 2;
            for (int i = start + 2; i < end; i++) packet.setByte(i, packet.getByte(i + length - 2));
            packet.writerIndex(end).setByte(start, PlayCompression.PAYLOAD);
        }
        packet.setByte(start + 1, entry.slot);
    }
}
