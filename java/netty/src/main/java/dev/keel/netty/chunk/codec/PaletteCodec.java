package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reversible coding of a 16x16x16 block palette or light layer. Confined to one channel. */
public final class PaletteCodec {
    private static final int CELLS = 4096;
    private static final int PLANE = 256;
    private static final int HEADER = 4;
    private static final int DIAGONAL = 24 * 8;
    private static final int GRADIENT = DIAGONAL + 24;
    private static final int REPEAT_ROW = GRADIENT + 16;
    private static final int TREE = REPEAT_ROW + 1;
    private final RangeCoder coder = new RangeCoder(TREE + (1 << 7));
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
        boolean light = offset == 2 && section.length == 2050
                && section[0] == (byte) 0x80 && section[1] == 16;
        if ((!light && offset < 3) || offset > section.length) {
            return section;
        }
        int bits = light ? 4 : section[2] & 255;
        int size = packedSize(bits);
        if (size == 0 || size > section.length - offset) {
            return section;
        }
        ByteBuffer input = ByteBuffer.wrap(section);
        if (light) input.order(ByteOrder.LITTLE_ENDIAN);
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
            // One light row is a single little-endian word. Only offer a copy
            // when both the preceding row and the row below agree.
            if (light && cell >= 2 * PLANE && input.getLong(pos - 8) == input.getLong(pos - 128)
                    && coder.bit(REPEAT_ROW, word == input.getLong(pos - 8))) {
                System.arraycopy(history, cell - 16, history, cell, 16);
                cell += 16;
                continue;
            }
            int limit = Math.min(cell + 64 / bits, history.length);
            while (cell < limit) {
                int value = (int) word & mask;
                history[cell] = (byte) symbol(cell, bits, value, light);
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
        boolean light = offset == 2 && length == 2050 && in.getUnsignedShort(in.readerIndex()) == 0x8010;
        int bits = light ? 4 : in.getUnsignedByte(in.readerIndex() + 2);
        int size = packedSize(bits);
        if (size == 0 || (!light && offset < 3) || offset + size > length || compressed < 4
                || compressed + HEADER >= size || in.readableBytes() < length - size + compressed) {
            throw new CorruptedFrameException("Invalid palette lengths");
        }
        byte[] section = new byte[length];
        in.readBytes(section, 0, offset);
        ByteBuffer output = ByteBuffer.wrap(section, offset, size);
        if (light) output.order(ByteOrder.LITTLE_ENDIAN);
        int cell = PLANE;
        coder.startReading(in.readSlice(compressed));
        try {
            while (cell < history.length) {
                int pos = output.position();
                if (light && cell >= 2 * PLANE && output.getLong(pos - 8) == output.getLong(pos - 128)
                        && coder.bit(REPEAT_ROW, false)) {
                    output.putLong(output.getLong(pos - 8));
                    System.arraycopy(history, cell - 16, history, cell, 16);
                    cell += 16;
                    continue;
                }
                long word = 0;
                for (int j = 0; j < 64 / bits && cell < history.length; j++, cell++) {
                    int value = symbol(cell, bits, 0, light);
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

    private int symbol(int i, int bits, int value, boolean light) {
        int x = history[i - 1];
        int z = history[i - 16];
        int y = history[i - PLANE];
        // At a boundary prefer an available neighbour over the previous row's tail.
        if ((i & 240) == 0) z = y;
        if ((i & 15) == 0) x = z;
        if (i < 2 * PLANE) y = z;
        int mask = (x == z ? 1 : 0) | (x == y ? 2 : 0) | (z == y ? 4 : 0);
        int group = Math.min(x, 7);
        if (light) {
            group = x == 0 ? 0 : x == 15 ? 1 : x < y ? 2 : 3;
        }
        int context = 24 * group + mask;
        if (coder.bit(context, value == x)) {
            return x;
        }
        if (z != x && coder.bit(context + 8, value == z)) {
            return z;
        }
        if (y != x && y != z && coder.bit(context + 16, value == y)) {
            return y;
        }
        if (light) {
            // Light usually changes by one level from the brightest neighbour.
            int max = Math.max(x, Math.max(y, z));
            int lower = max - 1;
            if (lower >= 0 && lower != x && lower != y && lower != z
                    && coder.bit(GRADIENT + mask, value == lower)) return lower;
            if (max < 15 && coder.bit(GRADIENT + 8 + mask, value == max + 1)) return max + 1;
        }
        int diagonal = history[i - 17];
        if (diagonal != x && diagonal != y && diagonal != z
                && coder.bit(DIAGONAL + mask, value == diagonal)) return diagonal;
        if (light && i >= 2 * PLANE) {
            int belowX = history[i - PLANE - 1];
            if (belowX != x && belowX != y && belowX != z
                    && coder.bit(DIAGONAL + 8 + mask, value == belowX)) return belowX;
            int belowZ = history[i - PLANE - 16];
            if (belowZ != x && belowZ != y && belowZ != z
                    && coder.bit(DIAGONAL + 16 + mask, value == belowZ)) return belowZ;
        }
        // A new index follows a binary tree, with one probability per prefix.
        int prefix = 1;
        for (int shift = bits - 1; shift >= 0; shift--) {
            boolean bit = coder.bit(TREE + prefix, (value & (1 << shift)) != 0);
            prefix = (prefix << 1) | (bit ? 1 : 0);
        }
        return prefix - (1 << bits);
    }
}
