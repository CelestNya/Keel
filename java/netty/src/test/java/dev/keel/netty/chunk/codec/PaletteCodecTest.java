package dev.keel.netty.chunk.codec;

import dev.keel.core.nativeio.NativeLibrary;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class PaletteCodecTest {
    private static final int OFFSET = 23;
    private final PaletteCodec encoder = new PaletteCodec();
    private final PaletteCodec decoder = new PaletteCodec();

    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    // Golden checksums from the Java codec, including the opaque prefix and suffix.
    private static long checksum(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    @Test
    void restoresEveryWidthIncludingPartialWordsAndOpaqueSuffix() {
        long[] expected = {2705636268L, 2552742024L, 1736485333L, 1820854515L};
        for (int bits = 4; bits <= 7; bits++) {
            byte[] original = section(bits, false);
            byte[] compressed = encoder.encode(original, OFFSET);
            assertEquals(expected[bits - 4], checksum(compressed));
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
    void lightRowsRoundTripAcrossFlatRegionsGradientsAndChangingHistory() {
        long[] expected = {2173105464L, 1073527947L, 4075500034L, 3392127017L};
        byte[] layer = new byte[2050];
        layer[0] = (byte) 0x80;
        layer[1] = 16;
        for (int pass = 0; pass < 4; pass++) {
            for (int i = 0; i < 4096; i += 2) {
                int x = i & 15;
                int z = (i >>> 4) & 15;
                int y = i >>> 8;
                int level = pass == 0 ? 0 : pass == 1 ? 15 : Math.max(0, 15 - x - z - Math.abs(y - 8));
                int next = pass < 2 ? level : Math.max(0, level - 1);
                layer[2 + i / 2] = (byte) (level | (next << 4));
            }
            if (pass == 3) layer[2049] = 0x57;
            byte[] encoded = encoder.encode(layer, 2);
            assertEquals(expected[pass], checksum(encoded));
            assertTrue(encoded.length < layer.length / 2);
            ByteBuf input = Unpooled.directBuffer().writeByte(7).skipBytes(1).writeBytes(encoded).writeInt(123);
            try {
                assertArrayEquals(layer, decoder.decode(input, layer.length));
                assertEquals(123, input.readInt());
            } finally {
                input.release();
            }
            encoded[4] ^= 1;
            reject(encoded, layer.length);
        }
        layer[1] = 15;
        assertSame(layer, encoder.encode(layer, 2));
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
