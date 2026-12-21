package dev.keel.netty.play;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

/** Three signed shorts, predicted either from the previous triplet or from zero. */
final class VectorCodec {
    private static final int[] WIDTHS = {0, 8, 12, 16};
    private static final int DELTA = 64;

    private VectorCodec() {
    }

    /** A repeated vector needs only the repeat flag in the packet tag. */
    static boolean write(ByteBuf in, ByteBuf out, short[] previous) {
        int absolute = 0;
        int delta = 0;
        int savings = 0;
        for (int i = 0; i < 3; i++) {
            short value = in.getShort(in.readerIndex() + 2 * i);
            int a = code(value);
            int d = code((short) (value - previous[i]));
            absolute |= a << (2 * i);
            delta |= d << (2 * i);
            savings += WIDTHS[a] - WIDTHS[d];
        }
        if (delta == 0) {
            in.skipBytes(6);
            return true;
        }
        int header = savings > 0 ? DELTA | delta : absolute;
        out.writeByte(header);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < 3; i++) {
            short value = in.readShort();
            int residual = savings > 0 ? value - previous[i] : value;
            previous[i] = value;
            int width = WIDTHS[(header >>> (2 * i)) & 3];
            buffer |= (residual & ((1 << width) - 1)) << bits;
            bits += width;
            while (bits >= 8) {
                out.writeByte(buffer);
                buffer >>>= 8;
                bits -= 8;
            }
        }
        if (bits > 0) {
            out.writeByte(buffer);
        }
        return false;
    }

    static void read(ByteBuf in, ByteBuf out, short[] previous, boolean repeat) {
        int header = repeat ? DELTA : in.readUnsignedByte();
        if (header >= 128) {
            throw new CorruptedFrameException("Invalid vector header");
        }
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < 3; i++) {
            int width = WIDTHS[(header >>> (2 * i)) & 3];
            while (bits < width) {
                buffer |= in.readUnsignedByte() << bits;
                bits += 8;
            }
            int residual = width == 0 ? 0 : (buffer << (32 - width)) >> (32 - width);
            int base = (header & DELTA) != 0 ? previous[i] : 0;
            previous[i] = (short) (base + residual);
            out.writeShort(previous[i]);
            buffer >>>= width;
            bits -= width;
        }
        if (buffer != 0) {
            throw new CorruptedFrameException("Nonzero vector padding");
        }
    }

    private static int code(short value) {
        if (value == 0) {
            return 0;
        }
        if (value >= -128 && value <= 127) {
            return 1;
        }
        return value >= -2048 && value <= 2047 ? 2 : 3;
    }
}
