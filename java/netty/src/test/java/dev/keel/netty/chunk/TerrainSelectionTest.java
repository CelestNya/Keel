package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TerrainSelectionTest {
    private final TerrainSelection selection = new TerrainSelection();
    private final Random random = new Random(16);

    private byte[] range(int length) {
        byte[] data = new byte[length];
        random.nextBytes(data);
        return data;
    }

    @Test
    void skipsUniformLightAndDeduplicatesRepeatedObservations() {
        selection.remember(new byte[2050]);
        byte[] terrain = range(4096);
        selection.remember(terrain);
        selection.remember(terrain.clone());
        assertEquals(1, selection.entries().size());
        assertArrayEquals(terrain, selection.entries().get(0));
    }

    @Test
    void variedRangesOutliveSmallOnesButEventuallyAgeOut() {
        byte[] varied = range(4096);
        selection.remember(varied);
        for (int i = 0; i < TerrainStore.LIMIT; i++) {
            selection.remember(range(256));
        }
        assertEquals(TerrainStore.LIMIT, selection.entries().size());
        assertTrue(selection.entries().contains(varied));
        for (int i = 0; i < 4096; i++) {
            selection.remember(range(256));
        }
        assertFalse(selection.entries().contains(varied));
    }

    @Test
    void fullManifestFitsEightKiBAndResolvesPinnedOrder() {
        for (int i = 0; i < TerrainStore.LIMIT; i++) {
            selection.remember(range(512));
        }
        byte[] ids = TerrainManifest.identifiers(selection.entries());
        assertEquals(8192, ids.length);
        ChunkStats stats = new ChunkStats();
        TerrainManifest manifest = new TerrainManifest(stats);
        EmbeddedChannel server = new EmbeddedChannel(manifest);
        try {
            assertFalse(server.writeInbound(Unpooled.buffer().writeInt(-1).writeByte(15).writeBytes(ids)));
            assertEquals(8197, stats.manifestBytes());
            int token = -1;
            for (byte[] data : selection.entries()) {
                assertEquals(token--, manifest.lookup(data));
            }
            assertEquals(0, manifest.lookup(range(1024)));
        } finally {
            server.finishAndReleaseAll();
        }
    }

    @Test
    void malformedIdentifierLengthsCloseTheChannel() {
        for (int length : new int[]{0, 15, 17, 8192 + 16}) {
            EmbeddedChannel server = new EmbeddedChannel(new TerrainManifest(new ChunkStats()));
            try {
                assertThrows(CorruptedFrameException.class, () ->
                        server.writeInbound(Unpooled.buffer().writeInt(-1).writeByte(15).writeZero(length)));
                assertFalse(server.isOpen());
            } finally {
                server.finishAndReleaseAll();
            }
        }
    }
}
