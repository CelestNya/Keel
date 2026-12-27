package dev.keel.netty.chunk.codec;

import dev.keel.core.nativeio.NativeGrid;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reversible coding of a 16x16x16 block palette or light layer. Confined to one channel. */
public final class PaletteCodec {
    /** Local hint for the prefix-free light layers and count-free palettes in protocol 338/340. */
    public static final int LEGACY_GRID = 0x8000;
    private static final int CELLS = 4096;
    private static final int HEADER = 4;
    private NativeGrid grid;

    private NativeGrid grid() {
        if (grid == null) grid = new NativeGrid();
        return grid;
    }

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
        boolean legacy = (offset & LEGACY_GRID) != 0;
        offset &= ~LEGACY_GRID;
        boolean light = legacy ? offset == 0 && section.length == 2048 : offset == 2 && section.length == 2050
                && section[0] == (byte) 0x80 && section[1] == 16;
        if ((!light && offset < 3) || offset > section.length) {
            return section;
        }
        int bits = light ? 4 : section[legacy ? 0 : 2] & 255;
        int size = packedSize(bits);
        if (size == 0 || size > section.length - offset) {
            return section;
        }
        ByteBuffer input = ByteBuffer.wrap(section);
        if (light) input.order(ByteOrder.LITTLE_ENDIAN);
        int mask = (1 << bits) - 1;
        int end = offset + size;
        if (!predictable(input, offset, end, bits, mask)) {
            return section;
        }
        grid().input(size).put(section, offset, size);
        ByteBuffer result = grid.transform(bits, light, false);
        int compressed = result.remaining();
        if (compressed == 0) return section;
        byte[] encoded = new byte[section.length - size + compressed + HEADER];
        ByteBuffer.wrap(encoded).putShort((short) offset).putShort((short) compressed)
                .put(section, 0, offset).put(result).put(section, end, section.length - end);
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
        return decode(in, length, false);
    }

    public byte[] decode(ByteBuf in, int length, boolean legacy) {
        if (in.readableBytes() < HEADER + 3) {
            throw new CorruptedFrameException("Truncated palette header");
        }
        int offset = in.readUnsignedShort();
        int compressed = in.readUnsignedShort();
        boolean light = legacy ? offset == 0 && length == 2048
                : offset == 2 && length == 2050 && in.getUnsignedShort(in.readerIndex()) == 0x8010;
        int bits = light ? 4 : in.getUnsignedByte(in.readerIndex() + (legacy ? 0 : 2));
        int size = packedSize(bits);
        if (size == 0 || (!light && offset < 3) || offset + size > length || compressed < 4
                || compressed + HEADER >= size || in.readableBytes() < length - size + compressed) {
            throw new CorruptedFrameException("Invalid palette lengths");
        }
        byte[] section = new byte[length];
        in.readBytes(section, 0, offset);
        in.readBytes(grid().input(compressed));
        ByteBuffer result = grid.transform(bits, light, true);
        if (result.remaining() != size) throw new CorruptedFrameException("Invalid palette stream");
        result.get(section, offset, size);
        in.readBytes(section, offset + size, length - offset - size);
        return section;
    }
}
