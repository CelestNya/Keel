package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Adaptive binary intervals shared by the grid writer and reader. Reset for each section. */
final class RangeCoder {
    private static final long MASK = 0xffff_ffffL;
    private final int[] zeros;
    private final int[] totals;
    private long low;
    private long high;
    private long code;
    private ByteBuffer output;
    private ByteBuf input;

    RangeCoder(int contexts) {
        zeros = new int[contexts];
        totals = new int[contexts];
    }

    void startWriting(ByteBuffer output) {
        this.output = output;
        reset();
    }

    void startReading(ByteBuf input) {
        this.input = input;
        output = null;
        code = input.readUnsignedInt();
        reset();
    }

    private void reset() {
        low = 0;
        high = MASK;
        Arrays.fill(zeros, 1);
        Arrays.fill(totals, 2);
    }

    /** On read, the current interval determines the bit instead of the supplied value. */
    boolean bit(int context, boolean value) {
        long split = low + (high - low) * zeros[context] / totals[context];
        boolean one = output != null ? value : code > split;
        totals[context]++;
        if (one) {
            low = split + 1;
        } else {
            high = split;
            zeros[context]++;
        }
        // Write the common high byte as soon as no later symbol can change it.
        while ((low ^ high) < (1 << 24)) {
            if (output != null) {
                output.put((byte) (low >>> 24));
            } else {
                if (!input.isReadable()) {
                    throw new CorruptedFrameException("Truncated palette stream");
                }
                code = ((code << 8) & MASK) | input.readUnsignedByte();
            }
            low = (low << 8) & MASK;
            high = ((high << 8) & MASK) | 255;
        }
        return one;
    }

    void finish() {
        if (output != null) {
            output.putInt((int) low);
        } else if (code != low || input.isReadable()) {
            throw new CorruptedFrameException("Invalid palette stream terminator");
        }
    }

    void clear() {
        input = null;
    }
}
