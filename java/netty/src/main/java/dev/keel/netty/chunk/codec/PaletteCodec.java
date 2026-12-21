package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;

/** Reversible coding of one 16x16x16 indirect block palette. Confined to one channel. */
public final class PaletteCodec {
    private static final int CELLS = 4096;
    private static final int PLANE = 256;
    private static final int HEADER = 4;
    private static final int MATCH_CONTEXTS = 24;
    private final RangeCoder coder = new RangeCoder(MATCH_CONTEXTS + (1 << 7));
    // The leading zero plane supplies the initial history. Every other value is
    // overwritten in scan order before being used as a predictor.
    private final byte[] history = new byte[PLANE + CELLS];
    private final ByteBuffer scratch = ByteBuffer.allocate(CELLS);

    /** Returns the exact number of packed bytes for supported widths, or zero. */
    public static int packedSize(int bits) {
        if (bits < 4 || bits > 7) {
            return 0;
        }
        int perWord = 64 / bits;
        return ((CELLS + perWord - 1) / perWord) * 8;
    }

    /** Keep the original bytes for cache identity and fall back on unsuitable sections. */
    public byte[] encode(byte[] section, int offset) {
        if (offset < 3 || offset > section.length) {
            return section;
        }
        int bits = section[2] & 255;
        int size = packedSize(bits);
        if (size == 0 || size > section.length - offset) {
            return section;
        }
        ByteBuffer input = ByteBuffer.wrap(section);
        int mask = (1 << bits) - 1;
        int cell = PLANE;
        int end = offset + size;
        if (!predictable(input, offset, end, bits, mask)) {
            return section;
        }
        scratch.clear();
        coder.startWriting(scratch);
        for (int pos = offset; pos < end; pos += 8) {
            long word = input.getLong(pos);
            int limit = Math.min(cell + 64 / bits, history.length);
            while (cell < limit) {
                int value = (int) word & mask;
                history[cell] = (byte) symbol(cell, bits, value);
                word >>>= bits;
                cell++;
            }
            // Non-zero padding must round-trip too. Dense grids are better left
            // to the outer stream compressor. Stop before filling the scratch buffer.
            if (word != 0 || scratch.position() >= size * 3 / 4) {
                return section;
            }
        }
        coder.finish();
        int compressed = scratch.position();
        if (HEADER + compressed > size * 3 / 4) {
            return section;
        }
        byte[] encoded = new byte[section.length - size + compressed + HEADER];
        ByteBuffer.wrap(encoded).putShort((short) offset).putShort((short) compressed)
                .put(section, 0, offset).put(scratch.array(), 0, compressed)
                .put(section, end, section.length - end);
        return encoded;
    }

    // Sample a pair every eight words. Uncorrelated indices rarely match
    // and needlessly exercising the bit model on noise is expensive.
    private static boolean predictable(ByteBuffer input, int offset, int end, int bits, int mask) {
        int matches = 0;
        int shift = 0;
        int lastPair = 64 - 2 * bits;
        for (int pos = offset; pos + 8 < end; pos += 64) {
            long word = input.getLong(pos) >>> shift;
            if (((word ^ (word >>> bits)) & mask) == 0 && ++matches >= 5) {
                return true;
            }
            // Rotate through pairs to avoid always sampling the same column.
            shift = shift + bits > lastPair ? 0 : shift + bits;
        }
        return false;
    }

    public byte[] decode(ByteBuf in, int length) {
        if (in.readableBytes() < HEADER + 3) {
            throw new CorruptedFrameException("Truncated palette header");
        }
        int offset = in.readUnsignedShort();
        int compressed = in.readUnsignedShort();
        int bits = in.getUnsignedByte(in.readerIndex() + 2);
        int size = packedSize(bits);
        if (size == 0 || offset < 3 || offset + size > length || compressed < 4
                || compressed + HEADER >= size || in.readableBytes() < length - size + compressed) {
            throw new CorruptedFrameException("Invalid palette lengths");
        }
        byte[] section = new byte[length];
        in.readBytes(section, 0, offset);
        ByteBuffer output = ByteBuffer.wrap(section, offset, size);
        int cell = PLANE;
        coder.startReading(in.readSlice(compressed));
        try {
            while (cell < history.length) {
                long word = 0;
                for (int j = 0; j < 64 / bits && cell < history.length; j++, cell++) {
                    int value = symbol(cell, bits, 0);
                    history[cell] = (byte) value;
                    word |= (long) value << (bits * j);
                }
                output.putLong(word);
            }
            coder.finish();
        } finally {
            coder.clear();
        }
        in.readBytes(section, offset + size, length - offset - size);
        return section;
    }

    private int symbol(int i, int bits, int value) {
        // Vanilla scans X, then Z, then Y. Use linear lags even at row
        // boundaries so the model needs no special edge symbols.
        int x = history[i - 1];
        int z = history[i - 16];
        int y = history[i - PLANE];
        int context = (x == z ? 1 : 0) | (x == y ? 2 : 0) | (z == y ? 4 : 0);
        if (coder.bit(context, value == x)) {
            return x;
        }
        if (z != x && coder.bit(context + 8, value == z)) {
            return z;
        }
        if (y != x && y != z && coder.bit(context + 16, value == y)) {
            return y;
        }
        // A new index follows a binary tree, with one probability per prefix.
        int prefix = 1;
        for (int shift = bits - 1; shift >= 0; shift--) {
            boolean bit = coder.bit(MATCH_CONTEXTS + prefix, (value & (1 << shift)) != 0);
            prefix = (prefix << 1) | (bit ? 1 : 0);
        }
        return prefix - (1 << bits);
    }
}
