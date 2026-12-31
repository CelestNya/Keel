package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

/** Minecraft VarInts shared by packet codecs and length framing. */
public final class VarInts {
    private VarInts() {
    }

    /** Use for transforms that must reproduce the original bytes when re-encoding. */
    public static int readCanonical(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int next = in.readUnsignedByte();
            if ((shift == 28 && next > 15) || (shift > 0 && next == 0)) {
                throw new CorruptedFrameException("Invalid play VarInt");
            }
            value |= (next & 127) << shift;
            if (next < 128) {
                return value;
            }
        }
        throw new CorruptedFrameException("Unterminated play VarInt");
    }

    public static void write(ByteBuf out, int value) {
        while ((value & ~127) != 0) {
            out.writeByte(value | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }
}
