package dev.keel.netty.play;

import dev.keel.netty.VarInts;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/** Deltas for standalone light updates. Only layers on the ordered stream enter history. */
final class LightCodec {
    private static final int BYTES = 2048;
    private static final int MAP_BYTES = BYTES / (8 * 8);
    private static final int MAX_LAYERS = 128;
    private static final int FULL = 0;
    private static final int SAME = 1;
    private static final int PATCH = 2;
    private final boolean legacy;

    LightCodec() { this(false); }
    LightCodec(boolean legacy) { this.legacy = legacy; }
    private final CRC32 checksum = new CRC32();
    private final Map<Layer, byte[]> history = new LinkedHashMap<Layer, byte[]>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Layer, byte[]> eldest) {
            return size() > 256;
        }
    };

    void encode(ByteBuf packet) {
        if (packet.readableBytes() < BYTES || packet.readableBytes() > (MAX_LAYERS + 1) * BYTES) {
            return;
        }
        ByteBuf in = packet.slice();
        Header header;
        try {
            header = new Header(in, legacy);
            // Reject unfamiliar layouts before touching the shared eviction order.
            for (int count : header.counts) {
                if (!legacy) require(VarInts.readCanonical(in) == count);
                for (int i = 0; i < count; i++) {
                    require(VarInts.readCanonical(in) == BYTES);
                    in.skipBytes(BYTES);
                }
            }
            require(!in.isReadable());
        } catch (IndexOutOfBoundsException | CorruptedFrameException unsupported) {
            return;
        }
        ByteBuf record = packet.alloc().buffer(packet.readableBytes() + 5);
        try {
            record.writeByte(PlayCompression.LIGHT).writeInt(crc(packet));
            in.readerIndex(0);
            record.writeBytes(in, header.length);
            for (int skyOrBlock = 0; skyOrBlock < 2; skyOrBlock++) {
                if (!legacy) VarInts.readCanonical(in);
                for (int i = 0; i < header.counts[skyOrBlock]; i++) {
                    in.skipBytes(2);
                    byte[] layer = new byte[BYTES];
                    in.readBytes(layer);
                    byte[] old = history.put(header.next(), layer);
                    writeLayer(record, old, layer);
                }
            }
            packet.writerIndex(packet.readerIndex()).writeBytes(record);
        } finally {
            record.release();
        }
    }

    ByteBuf decode(ByteBuf in, ByteBufAllocator alloc, int remaining) {
        int expected = in.readInt();
        int start = in.readerIndex();
        Header header = new Header(in, legacy);
        int size = header.length;
        for (int count : header.counts) {
            size += (legacy ? 0 : count < 128 ? 1 : 2) + count * (BYTES + 2);
        }
        require(size <= remaining);
        ByteBuf packet = alloc.buffer(size, size);
        try {
            packet.writeBytes(in, start, header.length);
            for (int count : header.counts) {
                if (!legacy) VarInts.write(packet, count);
                for (int i = 0; i < count; i++) {
                    Layer key = header.next();
                    byte[] layer = readLayer(in, history.get(key));
                    history.put(key, layer);
                    VarInts.write(packet, BYTES);
                    packet.writeBytes(layer);
                }
            }
            require(!in.isReadable() && crc(packet) == expected);
            return packet;
        } catch (RuntimeException failure) {
            packet.release();
            throw failure;
        }
    }

    private int crc(ByteBuf buffer) {
        checksum.reset();
        checksum.update(buffer.nioBuffer());
        return (int) checksum.getValue();
    }

    private static void writeLayer(ByteBuf out, byte[] old, byte[] layer) {
        if (old != null) {
            int start = out.writerIndex();
            out.writeByte(PATCH).writeZero(MAP_BYTES);
            for (int offset = 0; offset < BYTES; offset += 8) {
                long xor = 0;
                for (int j = offset; j < offset + 8; j++) {
                    xor = (xor << 8) | ((old[j] ^ layer[j]) & 255);
                }
                if (xor != 0) {
                    int index = start + 1 + offset / 64;
                    out.setByte(index, out.getByte(index) | (1 << ((offset / 8) & 7)));
                    out.writeLong(xor);
                }
            }
            int length = out.writerIndex() - start;
            if (length == 1 + MAP_BYTES) {
                out.writerIndex(start).writeByte(SAME);
                return;
            }
            if (length < BYTES + 1) {
                return;
            }
            out.writerIndex(start);
        }
        out.writeByte(FULL).writeBytes(layer);
    }

    private static byte[] readLayer(ByteBuf in, byte[] old) {
        int mode = in.readUnsignedByte();
        if (mode == FULL) {
            byte[] bytes = new byte[BYTES];
            in.readBytes(bytes);
            return bytes;
        }
        require(old != null);
        if (mode == SAME) {
            return old;
        }
        require(mode == PATCH);
        ByteBuf mask = in.readSlice(MAP_BYTES);
        for (int offset = 0; offset < BYTES; offset += 8) {
            if ((mask.getByte(offset / 64) & (1 << ((offset / 8) & 7))) != 0) {
                for (int i = 0; i < 8; i++) {
                    old[offset + i] ^= in.readByte();
                }
            }
        }
        return old;
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new CorruptedFrameException("Invalid light update");
        }
    }

    /** The first two masks index the lists. Empty-section masks pass through verbatim. */
    private static final class Header {
        final int[] counts = new int[2];
        final Layer[] layers = new Layer[MAX_LAYERS];
        final int length;
        int index;

        Header(ByteBuf in, boolean legacy) {
            int start = in.readerIndex();
            require(in.readUnsignedByte() < 128);
            int x = VarInts.readCanonical(in);
            int z = VarInts.readCanonical(in);
            if (legacy) require(in.readUnsignedByte() < 2); // trust edges
            int total = 0;
            for (int mask = 0; mask < 4; mask++) {
                int words = legacy ? 1 : VarInts.readCanonical(in);
                require(words >= 0 && words <= 4);
                for (int word = 0; word < words; word++) {
                    long bits = legacy ? VarInts.readCanonical(in) : in.readLong();
                    if (legacy) require((bits & ~0x3ffffL) == 0);
                    while (mask < 2 && bits != 0) {
                        require(total < MAX_LAYERS);
                        int section = word * 64 + Long.numberOfTrailingZeros(bits);
                        layers[total++] = new Layer(x, z, mask * 256 + section);
                        counts[mask]++;
                        bits &= bits - 1;
                    }
                }
            }
            require(total > 0);
            length = in.readerIndex() - start;
        }

        Layer next() {
            return layers[index++];
        }
    }

    private static final class Layer {
        final int x;
        final int z;
        final int section;

        Layer(int x, int z, int section) {
            this.x = x;
            this.z = z;
            this.section = section;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Layer)) {
                return false;
            }
            Layer layer = (Layer) other;
            return layer.x == x && layer.z == z && layer.section == section;
        }

        @Override public int hashCode() {
            return (x * 31 + z) * 31 + section;
        }
    }
}
