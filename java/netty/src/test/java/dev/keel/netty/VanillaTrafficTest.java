package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Random;
import java.util.concurrent.RejectedExecutionException;
import java.util.zip.DeflaterOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class VanillaTrafficTest {
    private static int frameSize(byte[] data) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DeflaterOutputStream zlib = new DeflaterOutputStream(output)) {
            zlib.write(data);
        }
        int body = output.size() + 2; // Test inputs are between 256 and 16383 bytes.
        return body + (body < 128 ? 1 : 2);
    }

    @Test void largeFragmentsOnOneChannelUseTheirOwnCompressedSizes() throws IOException {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(tasks::add);
        traffic.enableCompression(false);
        byte[] random = new byte[8192];
        new Random(12).nextBytes(random);
        byte[] zeros = new byte[8192];
        ByteBuf packet = Unpooled.buffer().writeByte(1);
        try {
            for (int i = 0; i < 12; i++) {
                packet.setIndex(0, 1).writeBytes(i % 2 == 0 ? random : zeros);
                traffic.record("custom_payload", packet, 1, random.length, "test:split");
            }
        } finally {
            assertTrue(packet.release());
        }
        assertEquals(12, tasks.size());
        while (!tasks.isEmpty()) tasks.removeLast().run();
        assertEquals(6L * (frameSize(random) + frameSize(zeros)), traffic.bytes());
        assertFalse(traffic.pending());
    }

    @Test void smallPayloadsLearnSeparateRatiosForChannelAndSize() throws IOException {
        VanillaTraffic traffic = new VanillaTraffic(Runnable::run);
        traffic.enableCompression(false);
        byte[] random = new byte[1024];
        new Random(7).nextBytes(random);
        byte[] zeros = new byte[1024];
        byte[] larger = new byte[4096];
        for (int i = 0; i < 32; i++) {
            for (byte[] data : new byte[][] {random, zeros, larger}) {
                ByteBuf packet = Unpooled.wrappedBuffer(data);
                try {
                    traffic.record("custom_payload", packet, 0, data.length,
                            data == zeros ? "test:b" : "test:a");
                } finally {
                    packet.release();
                }
            }
        }
        assertEquals(32L * (frameSize(random) + frameSize(zeros) + frameSize(larger)), traffic.bytes());
    }

    @Test void denserChunkSamplingIsLimitedToEarlyTerrain() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(tasks::add);
        traffic.enableCompression(false);
        ByteBuf buf = Unpooled.buffer().writeZero(256);
        try {
            for (int i = 0; i < 258 + 256; i++) {
                traffic.record("level_chunk_with_light", buf, 0, 256);
            }
            assertEquals(2 + 128 + 32, tasks.size());
        } finally {
            tasks.forEach(Runnable::run);
            buf.release();
        }
    }

    @Test void payloadBurstUsesBoundedCopiesAndLeavesRoomForOrdinarySamples() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(tasks::add);
        traffic.enableCompression(false);
        int size = 1 << 20;
        ByteBuf buf = Unpooled.buffer(size).writeZero(size);
        try {
            for (int i = 0; i < 32; i++) {
                traffic.record("custom_payload", buf, 0, size, "test:burst");
            }
            assertEquals(16, tasks.size());
            assertEquals(0, traffic.bytes());
            traffic.record("custom_payload", buf, 0, size, "test:new");
            traffic.record("level_chunk_with_light", buf, 0, 32768);
            assertEquals(18, tasks.size());
            tasks.removeFirst().run();
            // The first result also accounts for the 16 unsampled frames.
            long first = traffic.bytes();
            assertTrue(first > 0 && first < size);
            tasks.removeFirst().run();
            assertEquals(17 * (traffic.bytes() - first), first);
        } finally {
            tasks.forEach(Runnable::run);
            buf.release();
        }
        assertFalse(traffic.pending());
    }

    @Test void payloadChannelCardinalityIsBoundedAndOverflowIsStillSampled() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(tasks::add);
        traffic.enableCompression(false);
        ByteBuf buf = Unpooled.buffer().writeZero(512);
        try {
            for (int i = 0; i < 138; i++) {
                traffic.record("custom_payload", buf, 0, 512, "test:" + i);
            }
            // The last ten anonymous frames share two initial samples and one group of eight.
            assertEquals(128 + 3, tasks.size());
        } finally {
            tasks.forEach(Runnable::run);
            buf.release();
        }
    }

    @Test
    void countsLoginAndSmallFramesAcrossVarIntBoundary() {
        VanillaTraffic traffic = new VanillaTraffic(task -> fail("Should not compress"));
        ByteBuf buf = Unpooled.buffer().writeZero(255);
        try {
            traffic.record("hello", buf, 0, 127);
            assertEquals(128, traffic.bytes());
            traffic.enableCompression(true);
            traffic.record("login_finished", buf, 0, 127);
            traffic.record("test", buf, 0, 255);
            assertEquals(128 + 4 + 130 + 258, traffic.bytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void samplesUseIndependentZlibFramesAndNeverRetainThePacket() throws IOException {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(tasks::add);
        traffic.enableCompression(false);
        byte[] data = new byte[256];
        new Random(17).nextBytes(data);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DeflaterOutputStream zlib = new DeflaterOutputStream(output)) {
            zlib.write(data);
        }
        ByteBuf buf = Unpooled.buffer().writeInt(0).writeBytes(data);
        buf.readerIndex(buf.writerIndex());
        for (int i = 0; i < 2; i++) {
            traffic.record("test", buf, 4, data.length);
        }
        assertEquals(buf.writerIndex(), buf.readerIndex());
        buf.setZero(0, buf.writerIndex());
        assertTrue(buf.release());
        tasks.forEach(Runnable::run);
        assertEquals(2 * (2 + 2 + output.size()), traffic.bytes());
    }

    @Test
    void burstQueuesOnlySamplesAndUsesTheFirstResultForPendingBytes() throws IOException {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaSegments segments = new VanillaSegments(1460);
        VanillaTraffic traffic = new VanillaTraffic(tasks::add, segments);
        traffic.enableCompression(false);
        byte[] data = new byte[32768];
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream zlib = new DeflaterOutputStream(compressed)) {
            zlib.write(data);
        }
        int frame = 1 + 3 + compressed.size();
        ByteBuf buf = Unpooled.wrappedBuffer(data);
        try {
            for (int i = 0; i < 258; i++) {
                traffic.record("chunk", buf, 0, data.length);
            }
            assertEquals(2 + 32, tasks.size());
            assertTrue(traffic.pending());
            assertEquals(0, traffic.bytes());
            while (!tasks.isEmpty()) tasks.remove().run();
            assertEquals(258L * frame, traffic.bytes());
            assertEquals(258, segments.count());
            assertFalse(traffic.pending());

            for (int i = 0; i < 8; i++) {
                traffic.record("chunk", buf, 0, data.length);
            }
            assertEquals(1, tasks.size());
            assertEquals(265L * frame, traffic.bytes());
            tasks.remove().run();
            assertEquals(266L * frame, traffic.bytes());
            assertEquals(266, segments.count());
        } finally {
            buf.release();
        }
    }

    @Test void explicitBundlesAndChunkBatchesSurviveDelayedCompression() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaSegments segments = new VanillaSegments(1460);
        VanillaTraffic traffic = new VanillaTraffic(tasks::add, segments);
        traffic.enableCompression(true);
        ByteBuf buf = Unpooled.buffer().writeZero(1024);
        try {
            for (int i = 0; i < 3; i++) {
                traffic.record("chunk_batch_start", buf, 0, 1);
                traffic.record("level_chunk_with_light", buf, 0, 1024);
                traffic.record("chunk_batch_finished", buf, 0, 2);
            }
            traffic.record("bundle_delimiter", buf, 0, 1);
            traffic.record("add_entity", buf, 0, 26);
            traffic.record("set_entity_data", buf, 0, 42);
            traffic.record("bundle_delimiter", buf, 0, 1);
            traffic.record("block_update", buf, 0, 11);
            // One threshold, three chunk batches, one bundle, one update.
            assertEquals(6, segments.count());
            while (!tasks.isEmpty()) tasks.removeLast().run();
            assertEquals(6, segments.count());
        } finally {
            buf.release();
        }
    }

    @Test void deferredFramesCrossTheMssInTheirOwnBatch() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaSegments segments = new VanillaSegments(100);
        VanillaTraffic traffic = new VanillaTraffic(tasks::add, segments);
        traffic.enableCompression(false);
        ByteBuf buf = Unpooled.buffer().writeZero(256);
        try {
            for (int i = 0; i < 3; i++) {
                traffic.record("chunk_batch_start", buf, 0, 90);
                traffic.record("level_chunk_with_light", buf, 0, 256);
                traffic.record("chunk_batch_finished", buf, 0, 1);
            }
            assertEquals(3, segments.count());
            while (!tasks.isEmpty()) tasks.removeFirst().run();
            assertEquals(6, segments.count());
        } finally {
            buf.release();
        }
    }

    @Test void worldUpdatesUseTickBurstsOnlyOnNewerServers() {
        VanillaSegments segments = new VanillaSegments(1440);
        assertNull(segments.begin("move_entity_pos", 0));
        segments.enableTickBatches();
        Object batch = segments.begin("move_entity_pos", 0);
        assertNotNull(batch);
        assertSame(batch, segments.begin("rotate_head", 500_000));
        assertNotSame(batch, segments.begin("move_entity_pos", 50_000_000));
        assertNull(segments.begin("custom_payload", 50_100_000));
        assertNull(segments.begin("forget_level_chunk", 50_200_000));
    }

    @Test
    void rejectedSampleStillUsesAnAcceptedSampleInFlight() {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        VanillaTraffic traffic = new VanillaTraffic(task -> {
            if (!tasks.isEmpty()) throw new RejectedExecutionException();
            tasks.add(task);
        });
        traffic.enableCompression(false);
        ByteBuf buf = Unpooled.buffer().writeZero(1024);
        try {
            traffic.record("chunk", buf, 0, 1024);
            traffic.record("chunk", buf, 0, 1024);
            assertEquals(0, traffic.bytes());
            tasks.remove().run();
            assertTrue(traffic.bytes() > 0 && traffic.bytes() < 1024);
        } finally {
            buf.release();
        }
    }

    @Test
    void busyWorkerFallsBackWithoutInterruptingPacketHandling() {
        VanillaTraffic traffic = new VanillaTraffic(task -> { throw new RejectedExecutionException(); });
        traffic.enableCompression(false);
        ByteBuf buf = Unpooled.buffer().writeZero(256);
        try {
            traffic.record("test", buf, 0, 256);
            assertEquals(256, traffic.bytes());
            assertFalse(traffic.pending());
        } finally {
            buf.release();
        }
    }

    @Test
    void windowDropsOldBurstsAndResetsAfterPausesOrCounterResets() {
        TrafficWindow window = new TrafficWindow();
        window.sample(0, 100);
        for (int second = 1; second <= 5; second++) {
            window.sample(second * 1000L, 1100);
            assertEquals(1000.0 / second, window.rate(), 0.01);
        }
        window.sample(6000, 1100);
        assertEquals(0, window.rate());
        window.sample(15000, 2100);
        assertEquals(0, window.rate());
        window.sample(16000, 10);
        assertEquals(0, window.rate());
        assertEquals(10, window.bytes());
    }
}
