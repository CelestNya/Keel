package dev.keel.netty.chunk.codec;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class DeltaCodecTest {
    private final DeltaCodec codec = new DeltaCodec();

    @Test
    void sparseEditsWithChangingPaletteSizesPreserveTheBaseAndFollowingLiteral() {
        Random random = new Random(141);
        for (int pass = 0; pass < 500; pass++) {
            byte[] base = new byte[2048 + random.nextInt(1024)];
            random.nextBytes(base);
            byte[] original = base.clone();
            byte[] target = new byte[base.length + random.nextInt(25) - 12];
            int shared = Math.min(base.length, target.length);
            System.arraycopy(base, base.length - shared, target, target.length - shared, shared);
            target[0]++;
            target[target.length - 1]--;
            for (int edit = 0; edit < 20; edit++) {
                target[random.nextInt(target.length)]++;
            }
            byte[] patch = codec.encode(base, target);
            assertNotNull(patch);
            assertTrue(patch.length <= 256);
            ByteBuf record = Unpooled.directBuffer().writeBytes(patch).writeInt(-1);
            try {
                assertArrayEquals(target, DeltaCodec.decode(record, base, target.length));
                assertEquals(-1, record.readInt());
                assertArrayEquals(original, base);
            } finally {
                record.release();
            }
        }
    }

    @Test
    void rejectsDenseChangesAndBoundsTheEncodedSize() {
        byte[] target = new byte[4096];
        byte[] base = new byte[target.length];
        Arrays.fill(target, 0, 250, (byte) 1);
        assertEquals(256, codec.encode(base, target).length);
        target[250]++;
        assertNull(codec.encode(base, target));
        assertNull(codec.encode(new byte[256], Arrays.copyOf(target, 256)));
    }

    @Test
    void rejectsInvalidLengthsGapsAndRuns() {
        reject(0);
        reject(0, 6, 0);
        reject(0, 1, 0);
        reject(0, 4, 0, 0, 0, 0);
        reject(0, 5, 1, 0, 0, 1, 42);
        reject(0, 5, 0, 0, 0, 2, 42);
        reject(0, 10, 0, 255, 0, 1, 42, 0, 0, 0, 1, 42);
    }

    private static void reject(int... bytes) {
        ByteBuf in = Unpooled.buffer();
        try {
            for (int value : bytes) {
                in.writeByte(value);
            }
            assertThrows(CorruptedFrameException.class, () -> DeltaCodec.decode(in, new byte[256], 256));
        } finally {
            in.release();
        }
    }
}
