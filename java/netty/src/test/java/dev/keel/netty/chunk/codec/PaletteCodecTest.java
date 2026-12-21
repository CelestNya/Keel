package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PaletteCodecTest {
    private static final int OFFSET = 23;
    private final PaletteCodec encoder = new PaletteCodec();
    private final PaletteCodec decoder = new PaletteCodec();

    @Test
    void restoresEveryWidthIncludingPartialWordsAndOpaqueSuffix() {
        for (int bits = 4; bits <= 7; bits++) {
            byte[] original = section(bits, false);
            byte[] compressed = encoder.encode(original, OFFSET);
            assertTrue(compressed.length < original.length / 2);
            ByteBuf input = Unpooled.directBuffer().writeByte(42).writeBytes(compressed).writeInt(1234);
            try {
                input.skipBytes(1);
                assertArrayEquals(original, decoder.decode(input, original.length));
                assertEquals(1234, input.readInt());
            } finally {
                input.release();
            }
        }
    }

    @Test
    void denseGridsPaddingAndUnknownWidthsRemainLiteral() {
        byte[] noisy = section(4, true);
        assertSame(noisy, encoder.encode(noisy, OFFSET));
        byte[] padding = section(5, false);
        padding[OFFSET] |= (byte) 0x80;
        assertSame(padding, encoder.encode(padding, OFFSET));
        byte[] unsupported = section(4, false);
        unsupported[2] = 8;
        assertSame(unsupported, encoder.encode(unsupported, OFFSET));
        assertSame(unsupported, encoder.encode(unsupported, Integer.MAX_VALUE));
    }

    @Test
    void rejectsInvalidOffsetsLengthsAndNonCanonicalTermination() {
        byte[] original = section(6, false);
        byte[] encoded = encoder.encode(original, OFFSET);
        assertNotSame(original, encoded);
        int size = ByteBuffer.wrap(encoded).getShort(2) & 0xffff;
        for (int value : new int[]{0, 2, 65535}) {
            reject(ByteBuffer.wrap(encoded.clone()).putShort(0, (short) value).array(), original.length);
            reject(ByteBuffer.wrap(encoded.clone()).putShort(2, (short) value).array(), original.length);
        }
        reject(Arrays.copyOf(encoded, 6), original.length);
        reject(Arrays.copyOf(encoded, encoded.length - 1), original.length);
        reject(ByteBuffer.wrap(encoded.clone()).putShort(2, (short) (size - 1)).array(), original.length);
        encoded[4 + OFFSET + size - 1] ^= 1;
        reject(encoded, original.length);
    }

    private void reject(byte[] encoded, int length) {
        ByteBuf input = Unpooled.wrappedBuffer(encoded);
        try {
            assertThrows(CorruptedFrameException.class, () -> decoder.decode(input, length));
        } finally {
            input.release();
        }
    }

    private static byte[] section(int bits, boolean noise) {
        Random random = new Random(73);
        byte[] bytes = new byte[OFFSET + PaletteCodec.packedSize(bits) + 17];
        random.nextBytes(bytes);
        bytes[2] = (byte) bits;
        ByteBuffer out = ByteBuffer.wrap(bytes, OFFSET, PaletteCodec.packedSize(bits));
        int i = 0;
        while (i < 4096) {
            long word = 0;
            for (int j = 0; j < 64 / bits && i < 4096; j++, i++) {
                int value = noise || i % 41 == 0 ? random.nextInt(1 << bits) : (i / 128) % 8;
                word |= (long) value << (bits * j);
            }
            out.putLong(word);
        }
        return bytes;
    }
}
