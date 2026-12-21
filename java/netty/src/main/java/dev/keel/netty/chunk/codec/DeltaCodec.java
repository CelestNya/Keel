package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Sparse replacement runs over an immutable section or light layer. */
public final class DeltaCodec {
    private static final int MAX_PATCH = 256;
    private static final int RUN_HEADER = 4;
    private final ByteBuffer scratch = ByteBuffer.allocate(MAX_PATCH);

    /**
     * Align the tails so an extra palette entry before the packed grid does
     * not shift every word. Stop early on dense changes. A null means literal.
     */
    public byte[] encode(byte[] base, byte[] target) {
        int shift = base.length - target.length;
        int limit = Math.min(MAX_PATCH, target.length / 8);
        scratch.clear().position(2);
        int cursor = 0;
        int i = 0;
        while (i < target.length) {
            if (matches(base, target, i, shift)) {
                i++;
                continue;
            }
            int start = i;
            int end = i + 1;
            int available = limit - scratch.position() - RUN_HEADER;
            if (available < 1) {
                return null;
            }
            // Sending the intervening bytes costs no more than opening another run.
            while (++i < target.length && i - end <= RUN_HEADER) {
                if (!matches(base, target, i, shift)) {
                    end = i + 1;
                    if (end - start > available) {
                        return null;
                    }
                }
            }
            scratch.putShort((short) (start - cursor)).putShort((short) (end - start));
            scratch.put(target, start, end - start);
            cursor = end;
        }
        scratch.putShort(0, (short) (scratch.position() - 2));
        return Arrays.copyOf(scratch.array(), scratch.position());
    }

    private static boolean matches(byte[] base, byte[] target, int i, int shift) {
        return target[i] == (i + shift < 0 ? 0 : base[i + shift]);
    }

    public static byte[] decode(ByteBuf in, byte[] base, int length) {
        if (in.readableBytes() < 2) {
            throw new CorruptedFrameException("Truncated terrain delta");
        }
        int size = in.readUnsignedShort();
        if (size > in.readableBytes() || size + 2 > Math.min(MAX_PATCH, length / 8)) {
            throw new CorruptedFrameException("Invalid terrain delta length");
        }
        ByteBuf runs = in.readSlice(size);
        byte[] result = new byte[length];
        int shared = Math.min(base.length, length);
        System.arraycopy(base, base.length - shared, result, length - shared, shared);
        int cursor = 0;
        while (runs.isReadable()) {
            if (runs.readableBytes() < RUN_HEADER) {
                throw new CorruptedFrameException("Truncated terrain delta run");
            }
            cursor += runs.readUnsignedShort();
            int count = runs.readUnsignedShort();
            if (count == 0 || count > length - cursor || count > runs.readableBytes()) {
                throw new CorruptedFrameException("Invalid terrain delta run");
            }
            runs.readBytes(result, cursor, count);
            cursor += count;
        }
        return result;
    }
}
