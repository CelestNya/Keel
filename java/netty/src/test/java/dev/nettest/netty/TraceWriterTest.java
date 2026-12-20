package dev.nettest.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TraceWriterTest {
    /**
     * Writes the fixture that {@code native/crates/nettest-tools/tests/trace_fixture.rs} parses.
     * Changing it requires updating both tests.
     */
    static byte[] sampleTrace() throws Exception {
        long[] clock = {5_000, 6_000, 7_000, 305_000, 20_005_000, 20_006_000, 3_000_005_000L, 3_000_006_000L};
        int[] tick = {0};
        LongSupplier nanos = () -> clock[tick[0]++];
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter trace = new TraceWriter(bytes, false, 1_700_000_000_000L, nanos)) {
            trace.packet(true, "intention", padded(0x00, 0xF2, 0x05, 0x09, 0x6C), 2, 5);
            trace.flush();
            trace.packet(false, "keep_alive", padded(0x26, 1, 2, 3, 4, 5, 6, 7, 8), 2, 9);
            byte[] chunk = new byte[300];
            for (int i = 0; i < chunk.length; i++) {
                chunk[i] = (byte) (i * 7);
            }
            trace.packet(false, "level_chunk_with_light", Unpooled.wrappedBuffer(chunk), 0, chunk.length);
            trace.readComplete();
            trace.packet(true, "intention", padded(1, 2, 3), 2, 3);
            trace.flush();
            assertEquals(clock.length, tick[0]);
        }
        return bytes.toByteArray();
    }

    private static ByteBuf padded(int... values) {
        ByteBuf buf = Unpooled.buffer();
        buf.writeShort(0xFFFF);
        for (int value : values) {
            buf.writeByte(value);
        }
        return buf.writeShort(0xFFFF);
    }

    @Test
    void matchesSharedFixture() throws Exception {
        byte[] actual = sampleTrace();
        Path fixture = Paths.get(System.getProperty("nettest.fixtures"), "sample.nttrace");
        if (Boolean.getBoolean("nettest.updateFixtures")) {
            Files.createDirectories(fixture.getParent());
            Files.write(fixture, actual);
        }
        assertArrayEquals(Files.readAllBytes(fixture), actual);
    }

    @Test
    void headerAndTypeDictionary() throws Exception {
        byte[] trace = sampleTrace();
        byte[] magic = new byte[8];
        System.arraycopy(trace, 0, magic, 0, 8);
        assertArrayEquals(TraceWriter.MAGIC, magic);
        assertEquals(0, trace[8]);
        assertEquals(TraceWriter.VERSION, trace[9]);
        assertEquals(0, trace[10], "client side");
        // First record defines type 0 = "intention".
        assertEquals(1, trace[19]);
        assertEquals(0, trace[20]);
        assertEquals("intention".length(), trace[21]);
    }
}
