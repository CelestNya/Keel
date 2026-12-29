package dev.keel.netty.chunk;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;

import static dev.keel.netty.chunk.ChunkLayout.longs;
import static dev.keel.netty.chunk.ChunkLayout.require;
import static dev.keel.netty.chunk.ChunkLayout.varInt;

/** The packet prefix through the section byte count, relative to the start of a slice. */
final class ChunkHeader {
    // Optional flags in the part count, never in the dictionary descriptor.
    static final int HEIGHTMAP = 0x8000;
    static final int COMPACT = 0x4000;
    private static final int WORDS = 37;
    private static final int MASK = 511;

    final long position;
    final int sectionBytes;
    final int flags;
    private int[] offsets;
    private int count;

    ChunkHeader(ByteBuf in, boolean compact) {
        this(in, compact, null);
    }

    ChunkHeader(ByteBuf in, boolean compact, ChunkCache.Format format) {
        varInt(in);
        position = in.readLong();
        boolean biomes = false;
        if (format == ChunkCache.Format.BITSET_SECTIONS) {
            longs(in, varInt(in));
            biomes = true;
        } else if (format == ChunkCache.Format.HEIGHTMAPS) {
            biomes = in.readBoolean();
            require(varInt(in) <= 0xffff);
        }
        if (compact) {
            // Numeric map IDs and VarInt array lengths.
            int maps = varInt(in);
            require(maps <= in.readableBytes() / 2);
            for (int i = 0; i < maps; i++) {
                varInt(in);
                array(in, varInt(in));
            }
        } else {
            // Through 1.20.1 the game writes an empty UTF root name. Newer versions omit it.
            require(in.readUnsignedByte() == 10);
            if (in.readableBytes() >= 3 && in.getUnsignedShort(in.readerIndex()) == 0) in.skipBytes(2);
            for (int tag = in.readUnsignedByte(); tag != 0; tag = in.readUnsignedByte()) {
                require(tag == 12);
                in.skipBytes(in.readUnsignedShort());
                array(in, in.readInt());
            }
        }
        if (biomes) {
            int entries = varInt(in);
            require(entries <= 4096);
            for (int i = 0; i < entries; i++) varInt(in);
        }
        sectionBytes = varInt(in);
        flags = count == 0 || in.readerIndex() > ChunkDictionary.BLOCK_SIZE
                ? 0 : HEIGHTMAP | (compact ? COMPACT : 0);
    }

    private void array(ByteBuf in, int words) {
        int start = in.readerIndex();
        longs(in, words);
        if (words == WORDS && in.readerIndex() <= ChunkDictionary.BLOCK_SIZE) {
            if (offsets == null) {
                offsets = new int[ChunkDictionary.BLOCK_SIZE / (WORDS * Long.BYTES)];
            }
            offsets[count++] = start;
        }
    }

    static void restore(byte[] literal, boolean compact, int size) {
        restore(literal, compact, size, null);
    }

    static void restore(byte[] literal, boolean compact, int size, ChunkCache.Format format) {
        ByteBuf in = Unpooled.wrappedBuffer(literal);
        try {
            ChunkHeader header = new ChunkHeader(in, compact, format);
            require(header.flags != 0 && !in.isReadable() && header.sectionBytes <= size - literal.length);
            header.transform(literal, true);
        } catch (IndexOutOfBoundsException | IllegalArgumentException invalid) {
            throw new CorruptedFrameException("Invalid predicted chunk header", invalid);
        } finally {
            in.release();
        }
    }

    void transform(byte[] literal, boolean inverse) {
        ByteBuffer data = ByteBuffer.wrap(literal);
        for (int map = 0; map < count; map++) {
            int left = 0;
            int above = 0;
            int cell = 0;
            for (int w = 0; w < WORDS; w++) {
                int pos = offsets[map] + w * Long.BYTES;
                long word = data.getLong(pos);
                // Replace only live fields, including just four in the last word.
                for (int shift = 0; shift < 63 && cell < 256; shift += 9, cell++) {
                    boolean first = (cell & 15) == 0;
                    int prediction = first ? above : left;
                    int value = (int) (word >>> shift) & MASK;
                    int replacement;
                    if (inverse) {
                        int delta = (value >>> 1) ^ -(value & 1);
                        left = (prediction + delta) & MASK;
                        replacement = left;
                    } else {
                        int delta = ((value - prediction + 256) & MASK) - 256;
                        replacement = (delta << 1) ^ (delta >> 31);
                        left = value;
                    }
                    if (first) {
                        above = left;
                    }
                    word ^= (long) (value ^ replacement) << shift;
                }
                data.putLong(pos, word);
            }
        }
    }
}
