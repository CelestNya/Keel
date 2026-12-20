package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkCompressionTest {
    @Test
    void revisitingBeyondTheZstdWindowReducesEncodedTraffic() throws Exception {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
        // A 256 KiB working set exceeds the 64 KiB zstd window in this test.
        byte[][] packets = new byte[8][32 << 10];
        Random random = new Random(731);
        for (byte[] packet : packets) {
            random.nextBytes(packet);
        }
        long baseline = revisitBytes(packets, false);
        long cached = revisitBytes(packets, true);
        assertTrue(cached < baseline / 10, "cached=" + cached + ", baseline=" + baseline);
    }

    private static long revisitBytes(byte[][] packets, boolean cache) throws Exception {
        ChunkEncoder encoder = new ChunkEncoder(new TerrainManifest(new ChunkStats()));
        ChunkStats stats = new ChunkStats();
        // The optimistic encoder is usable immediately. Both directions use the same codec.
        try (NativeSession session = NativeSession.client(NativeSession.ALGORITHM_ZSTD, 3, 16, 24)) {
            int before = 0;
            for (int pass = 0; pass < 2; pass++) {
                before = session.pendingWire();
                for (byte[] bytes : packets) {
                    ByteBuf packet = Unpooled.directBuffer().writeBytes(bytes);
                    try {
                        if (cache) {
                            encoder.encode(packet, ChunkTestData.layout(packet), stats);
                        }
                        session.write(packet.nioBuffer(), 0, packet.readableBytes());
                    } finally {
                        packet.release();
                    }
                }
            }
            return session.pendingWire() - before;
        }
    }
}
