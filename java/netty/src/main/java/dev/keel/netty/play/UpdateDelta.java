package dev.keel.netty.play;

import dev.keel.netty.NettyTransport;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.handler.codec.CorruptedFrameException;

/** Connection-local prediction of serialized updates. No assumptions about NBT or mod schemas. */
final class UpdateDelta {
    private static final int MIN = 96;
    private static final int MAX = 2048;
    private static final int CHANGES = 16;
    private final byte[][] slots = new byte[256][];

    static final class Sender {
        private final UpdateDelta history = new UpdateDelta();
        private final boolean[] defined = new boolean[256];
        private final int[] offsets = new int[CHANGES];
        private final byte[] changes = new byte[CHANGES];

        boolean encode(ByteBuf packet, boolean payload) {
            int size = packet.readableBytes();
            if (size < MIN || size > MAX) return false;
            int start = packet.readerIndex();
            // Include the channel and a likely target address. Collisions only affect prediction.
            int prefix = NettyTransport.FIXED_ENTITY_IDS ? 11 : 9;
            if (payload) {
                int name = packet.getUnsignedByte(start + 1);
                if (name == 0 || name > 127 || name + 12 > size) return false;
                prefix = name + (NettyTransport.FIXED_ENTITY_IDS ? 12 : 10);
            }
            int hash = size;
            for (int i = 0; i < prefix; i++) hash = 31 * hash + packet.getByte(start + i);
            int slot = (hash * 0x9e3779b9) >>> 24;
            byte[] previous = history.slots[slot];
            if (previous == null || previous.length != size) {
                previous = new byte[size];
                history.slots[slot] = previous;
                packet.getBytes(start, previous);
                defined[slot] = false;
                return false;
            }

            int count = 0;
            for (int i = 0; i < size; i++) {
                byte value = packet.getByte(start + i);
                if (value == previous[i]) continue;
                if (count == CHANGES) {
                    packet.getBytes(start, previous);
                    defined[slot] = false;
                    return false;
                }
                offsets[count] = i;
                changes[count++] = (byte) (value - previous[i]);
            }
            if (!defined[slot]) {
                // Let Zstd handle exact repetitions. Seed only after a sparse change.
                if (count == 0 || packet.maxWritableBytes() < 2) return false;
                packet.getBytes(start, previous);
                packet.writerIndex(start).writeByte(PlayCompression.SEED).writeByte(slot).writeBytes(previous);
                defined[slot] = true;
                return true;
            }

            packet.writerIndex(start).writeByte(PlayCompression.PATCH).writeByte(slot);
            int next = 0;
            for (int i = 0; i < count; i++) {
                int pos = offsets[i];
                VarInts.write(packet, pos - next);
                packet.writeByte(changes[i]);
                previous[pos] += changes[i];
                next = pos + 1;
            }
            return true;
        }
    }

    ByteBuf decode(boolean seed, ByteBuf in, ByteBufAllocator alloc, int remaining) {
        int slot = in.readUnsignedByte();
        if (seed) {
            int size = in.readableBytes();
            if (size < MIN || size > MAX || in.getByte(in.readerIndex()) < 0 || size > remaining) {
                throw new CorruptedFrameException("Invalid update seed");
            }
            slots[slot] = new byte[size];
            in.getBytes(in.readerIndex(), slots[slot]);
            return in.readSlice(size).retain();
        }
        byte[] data = slots[slot];
        if (data == null || data.length > remaining) throw new CorruptedFrameException("Invalid update slot");
        int next = 0;
        for (int i = 0; in.isReadable(); i++) {
            int gap = VarInts.read(in);
            if (i >= CHANGES || gap < 0 || gap >= data.length - next) {
                throw new CorruptedFrameException("Invalid update offset");
            }
            next += gap;
            data[next++] += in.readByte();
        }
        if (data[0] < 0) throw new CorruptedFrameException("Invalid update ID");
        return alloc.buffer(data.length, data.length).writeBytes(data);
    }
}
