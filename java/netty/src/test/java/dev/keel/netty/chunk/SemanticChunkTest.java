package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.netty.chunk.codec.PaletteCodec;
import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SemanticChunkTest {
    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    private static void varInt(ByteBuf out, int value) {
        while (value > 127) {
            out.writeByte(value | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static void section(ByteBuf out, int bits, int words) {
        out.writeShort(10).writeByte(bits).writeByte(2).writeByte(0).writeByte(1);
        varInt(out, words);
        for (int i = 0; i < words; i++) {
            out.writeLong(i);
        }
        out.writeZero(3); // Single-valued biome palette.
    }

    private static ByteBuf packet(boolean changed) {
        ByteBuf out = Unpooled.buffer();
        out.writeByte(39).writeInt(12).writeInt(-7).writeByte(10).writeByte(0);
        ByteBuf sections = Unpooled.buffer();
        try {
            section(sections, changed ? 5 : 4, changed ? 342 : 256);
            section(sections, 6, 410);
            varInt(out, sections.readableBytes());
            out.writeBytes(sections);
        } finally {
            sections.release();
        }
        out.writeZero(5); // Empty block entities and four light masks.
        out.writeByte(1);
        varInt(out, 2048);
        for (int i = 0; i < 512; i++) {
            out.writeInt(i);
        }
        return out.writeByte(0);
    }

    @Test
    void exactVersionsShareOnlyBoundedSpatialResults() {
        TerrainHistory history = new TerrainHistory();
        TerrainHistory.Match match = new TerrainHistory.Match();
        ByteBuf data = packet(false);
        try {
            ChunkLayout layout = ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT);
            assertNotNull(layout);
            int offset = layout.descriptor(0);
            int length = layout.descriptor(1) & ~ChunkLayout.PERSIST;
            int grid = layout.paletteOffset(1);
            history.lookup(layout, 1, data, offset, length, match);
            TerrainHistory.Version first = match.current;
            byte[] encoded = first.encode(new PaletteCodec(), grid);
            assertNotSame(first.data, encoded);
            history.lookup(layout, 1, data, offset, length, match);
            assertSame(first, match.current);
            assertSame(encoded, match.current.encode(new PaletteCodec(), grid));
            assertSame(first.data, first.encode(new PaletteCodec(), 0));
            data.setByte(offset + length - 1, 1);
            history.lookup(layout, 1, data, offset, length, match);
            assertNotSame(first, match.current);
            assertSame(first.data, match.base);
            assertEquals(0, first.data[length - 1]);
            data.setByte(offset + length - 1, 0);
            history.lookup(layout, 1, data, offset, length, match);
            assertSame(first, match.current);
            assertEquals(1, match.base[length - 1]);

            byte[] large = new byte[ChunkDictionary.BLOCK_SIZE];
            large[2] = 4;
            TerrainHistory.Version full = new TerrainHistory.Version(0, 1, large, 3);
            byte[] result = full.encode(new PaletteCodec(), 3);
            assertNotSame(large, result);
            assertNotSame(result, full.encode(new PaletteCodec(), 3));
        } finally {
            data.release();
        }
    }

    @Test
    void concurrentChannelsKeepIndependentTokensAndRestoreEachPlayersBytes() throws Exception {
        TerrainHistory history = new TerrainHistory();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            Future<?>[] tasks = new Future<?>[8];
            for (int i = 0; i < tasks.length; i++) {
                int player = i;
                tasks[i] = workers.submit(() -> {
                    ChunkStats stats = new ChunkStats();
                    ChunkEncoder encoder = new ChunkEncoder(new TerrainManifest(stats), history, true, true);
                    EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), null, true, true));
                    try {
                        for (int pass = 0; pass < 12; pass++) {
                            ByteBuf data = packet((player + pass) % 3 == 0);
                            if (pass % 4 == 1) data.setByte(data.writerIndex() - 2, player);
                            byte[] original = ByteBufUtil.getBytes(data);
                            encoder.encode(data, ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT), stats);
                            assertTrue(client.writeInbound(data));
                            ByteBuf restored = client.readInbound();
                            try {
                                assertArrayEquals(original, ByteBufUtil.getBytes(restored));
                            } finally {
                                restored.release();
                            }
                        }
                    } finally {
                        client.finishAndReleaseAll();
                    }
                });
            }
            for (Future<?> task : tasks) task.get(10, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void onlyTheFirstCopyCarriesThePaletteStream() {
        ChunkEncoder encoder = new ChunkEncoder(new TerrainManifest(new ChunkStats()));
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), null));
        int descriptor = ChunkCache.HEADER + ChunkCache.TOKEN_BYTES;
        try {
            for (int pass = 0; pass < 2; pass++) {
                ByteBuf data = packet(false);
                byte[] original = ByteBufUtil.getBytes(data);
                encoder.encode(data, ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT), new ChunkStats());
                int flags = data.getUnsignedShort(descriptor);
                assertEquals(pass == 0, (flags & ChunkLayout.PALETTE) != 0);
                assertEquals(pass == 0, data.getInt(descriptor + 2) == 0);
                assertTrue(client.writeInbound(data));
                ByteBuf restored = client.readInbound();
                try {
                    assertArrayEquals(original, ByteBufUtil.getBytes(restored));
                } finally {
                    restored.release();
                }
            }
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void protocol763PreservesZeroPaddingAfterSections() {
        for (int padding = 1; padding <= 16; padding++) {
            ByteBuf data = Unpooled.buffer();
            data.writeByte(39).writeInt(12).writeInt(-7).writeByte(10).writeShort(0).writeByte(0);
            varInt(data, 24 * 8 + padding);
            data.writeZero(24 * 8 + padding);
            int last = data.writerIndex() - 1;
            data.writeZero(5).writeByte(1);
            varInt(data, 2048);
            data.writeZero(2048).writeByte(0);
            data.setByte(last, 1);
            assertNull(ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NAMED_NBT));
            data.setByte(last, 0);
            roundTrip(data, 1, ChunkCache.Format.NAMED_NBT);
        }
    }

    @Test
    void protocol778UsesOneBiomePerBlockAndEightIndirectBits() {
        for (int bits = 1; bits <= 8; bits++) {
            ByteBuf data = Unpooled.buffer();
            data.writeByte(39).writeInt(12).writeInt(-7).writeByte(0);
            int bytes = (1 + 4095 / (64 / bits)) * 8;
            varInt(data, 10 + bytes + 8);
            data.writeZero(6).writeByte(bits).writeByte(2).writeByte(1).writeByte(2);
            data.writeZero(bytes).writeZero(8).writeZero(5).writeByte(1);
            varInt(data, 2048);
            data.writeZero(2048).writeByte(0);
            roundTrip(data, 1, ChunkCache.Format.BLOCK_BIOMES);
        }
    }

    private static void roundTrip(ByteBuf data, int sky, ChunkCache.Format format) {
        byte[] original = ByteBufUtil.getBytes(data);
        ChunkLayout layout = ChunkLayout.parse(data, sky, 0, format);
        assertNotNull(layout);
        new ChunkEncoder(new TerrainManifest(new ChunkStats())).encode(data, layout, new ChunkStats());
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), null));
        try {
            assertTrue(client.writeInbound(data));
            ByteBuf restored = client.readInbound();
            try {
                assertArrayEquals(original, ByteBufUtil.getBytes(restored));
            } finally {
                restored.release();
            }
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void fixedPalettesWithoutFluidCountsPreserveTheLastEmptySection() {
        ByteBuf data = Unpooled.buffer();
        data.writeByte(39).writeInt(12).writeInt(-7);
        data.writeByte(1).writeByte(2).writeByte(1).writeLong(43);
        varInt(data, 6 + 2048 + 2 + 6);
        data.writeShort(4096).writeByte(4).writeByte(2).writeByte(0).writeByte(1);
        data.writeZero(2048).writeZero(2).writeZero(6).writeZero(7);
        roundTrip(data, 0, ChunkCache.Format.FIXED_PALETTES);
    }

    @Test
    void fixedPalettesPreserveZeroPaddingAndRejectNonzeroTrailingBytes() {
        ByteBuf data = Unpooled.buffer();
        data.writeByte(39).writeInt(12).writeInt(-7);
        data.writeByte(1).writeByte(2).writeByte(1).writeLong(43);
        varInt(data, 6 + 2048 + 2 + 6 + 4);
        data.writeShort(4096).writeByte(4).writeByte(2).writeByte(0).writeByte(1);
        data.writeZero(2048).writeZero(2).writeZero(6).writeZero(4).writeZero(7);
        ByteBuf invalid = data.copy();
        try {
            invalid.setByte(invalid.writerIndex() - 8, 1);
            assertNull(ChunkLayout.parse(invalid, 0, 0, ChunkCache.Format.FIXED_PALETTES));
        } finally {
            invalid.release();
        }
        roundTrip(data, 0, ChunkCache.Format.FIXED_PALETTES);
    }

    @Test
    void compactSectionsRoundTripWithFluidCountsAndFixedSizePalettes() {
        ByteBuf data = Unpooled.buffer();
        data.writeByte(39).writeInt(12).writeInt(-7);
        data.writeByte(1).writeByte(2).writeByte(1).writeLong(43); // One heightmap.
        varInt(data, 8 + 8 + 2048 + 2);
        data.writeZero(8); // Empty section with two single-value palettes.
        data.writeShort(4096).writeShort(16).writeByte(4).writeByte(2).writeByte(0).writeByte(1);
        data.writeZero(2048).writeZero(2).writeZero(7); // Block data, biome, metadata and empty light.
        byte[] original = ByteBufUtil.getBytes(data);
        ChunkLayout layout = ChunkLayout.parse(data, 0, 0, ChunkCache.Format.COMPACT);
        assertNotNull(layout);
        new ChunkEncoder(new TerrainManifest(new ChunkStats())).encode(data, layout, new ChunkStats());
        assertTrue(data.readableBytes() < original.length / 2);
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), null));
        try {
            assertTrue(client.writeInbound(data));
            ByteBuf restored = client.readInbound();
            try {
                assertArrayEquals(original, ByteBufUtil.getBytes(restored));
            } finally {
                restored.release();
            }
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void rejectsPaletteFlagsOnReferences() {
        ByteBuf data = packet(false);
        new ChunkEncoder(new TerrainManifest(new ChunkStats())).encode(
                data, ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT), new ChunkStats());
        int descriptor = ChunkCache.HEADER + ChunkCache.TOKEN_BYTES;
        data.setInt(descriptor + 2, 1);
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), null));
        try {
            assertThrows(CorruptedFrameException.class, () -> client.writeInbound(data));
            assertFalse(client.isOpen());
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void changingPaletteWidthPreservesNextSectionAndLightAcrossLogins() {
        TerrainSnapshot cold = new TerrainSnapshot();
        cold.activate(ignored -> fail("No snapshot loaded"));
        exchange(false, new TerrainManifest(new ChunkStats()), cold);
        List<TerrainRange> entries = cold.entries();
        assertEquals(3, entries.size(), "only terrain and light are eligible");

        TerrainSnapshot warm = new TerrainSnapshot();
        TerrainManifest manifest = new TerrainManifest(new ChunkStats());
        EmbeddedChannel server = new EmbeddedChannel(manifest);
        try {
            warm.activate(ranges -> {
                ByteBuf offer = Unpooled.buffer().writeInt(-1).writeByte(15);
                offer.writeBytes(TerrainManifest.identifiers(ranges));
                assertFalse(server.writeInbound(offer));
            });
            warm.load(entries);
            warm.observe(TerrainCell.at(12, -7), new byte[0][]);
            ChunkStats stats = exchange(true, manifest, warm);
            assertEquals(2, stats.persistentHits());
            assertTrue(stats.savedBytes() > 5000);
            assertEquals(3, warm.entries().size());
        } finally {
            server.finishAndReleaseAll();
        }
    }

    private static ChunkStats exchange(boolean changed, TerrainManifest manifest, TerrainSnapshot snapshot) {
        ByteBuf data = packet(changed);
        byte[] original = ByteBufUtil.getBytes(data);
        ChunkLayout layout = ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT);
        assertNotNull(layout);
        ChunkStats sent = new ChunkStats();
        new ChunkEncoder(manifest).encode(data, layout, sent);
        ChunkStats received = new ChunkStats();
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(received, snapshot));
        try {
            assertTrue(client.writeInbound(data));
            ByteBuf result = client.readInbound();
            try {
                assertArrayEquals(original, ByteBufUtil.getBytes(result));
                assertEquals(sent.persistentHits(), received.persistentHits());
            } finally {
                result.release();
            }
            return received;
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void corruptRecordCannotTriggerAManifest() {
        TerrainSnapshot snapshot = new TerrainSnapshot();
        snapshot.activate(ignored -> fail("A corrupt packet triggered the offer"));
        snapshot.load(Collections.singletonList(new TerrainRange(TerrainCell.at(12, -7), new byte[256])));
        ByteBuf data = packet(false);
        ChunkEncoder encoder = new ChunkEncoder(new TerrainManifest(new ChunkStats()));
        encoder.encode(data, ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT), new ChunkStats());
        data.setInt(9, ~data.getInt(9));
        EmbeddedChannel client = new EmbeddedChannel(new ChunkDecoder(new ChunkStats(), snapshot));
        try {
            assertThrows(CorruptedFrameException.class, () -> client.writeInbound(data));
            assertTrue(snapshot.entries().isEmpty());
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    void unsupportedLayoutsLeavePacketUntouched() {
        ByteBuf data = packet(false);
        try {
            byte[] original = ByteBufUtil.getBytes(data);
            assertNull(ChunkLayout.parse(data, 0, 1, ChunkCache.Format.NBT));
            assertArrayEquals(original, ByteBufUtil.getBytes(data));
            data.setByte(10, 1);
            assertNull(ChunkLayout.parse(data, 1, 0, ChunkCache.Format.NBT));
        } finally {
            data.release();
        }
    }

    @Test
    void manifestCannotBeReplacedDuringPlay() {
        EmbeddedChannel server = new EmbeddedChannel(new TerrainManifest(new ChunkStats()));
        try {
            assertFalse(server.writeInbound(Unpooled.buffer().writeInt(-1).writeByte(15).writeZero(TerrainManifest.ID_BYTES)));
            assertThrows(CorruptedFrameException.class, () ->
                    server.writeInbound(Unpooled.buffer().writeInt(-1).writeByte(15).writeZero(TerrainManifest.ID_BYTES)));
            assertFalse(server.isOpen());
        } finally {
            server.finishAndReleaseAll();
        }
    }

    @Test
    void unadvertisedReferencesAreRejected() {
        TerrainSnapshot snapshot = new TerrainSnapshot();
        assertThrows(CorruptedFrameException.class, () -> snapshot.resolve(-1));
        assertThrows(CorruptedFrameException.class, () -> snapshot.resolve(Integer.MIN_VALUE));
    }
}
