package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.netty.chunk.storage.TerrainCell;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static dev.keel.netty.chunk.ChunkCache.Format.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyChunkTest {
    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    private static ByteBuf number(ByteBuf data, int n) {
        while ((n & ~127) != 0) {
            data.writeByte(n | 128);
            n >>>= 7;
        }
        return data.writeByte(n);
    }

    private static void exchange(ChunkCache.Format format, ByteBuf original) {
        ChunkStats sent = new ChunkStats(), received = new ChunkStats();
        ChunkEncoder encoder = new ChunkEncoder(new TerrainManifest(sent), new TerrainHistory(), true, true);
        ChunkCache.Format profile = format == BULK ? ANVIL : format == LIGHT_MASKS ? HEIGHTMAPS
                : format == BITSET_LIGHT ? BITSET_SECTIONS : format;
        EmbeddedChannel peer = new EmbeddedChannel(new ChunkDecoder(received, null, true, true, profile));
        try {
            ChunkLayout layout = ChunkLayout.parse(original, format == BITSET_LIGHT ? 1 : 0, 0, format);
            assertNotNull(layout);
            assertEquals(0, ChunkLayout.cell(original, profile).distance(TerrainCell.at(-65, 80)));
            assertEquals(0, layout.descriptor(0) & ChunkLayout.PERSIST);
            if (format == HEIGHTMAPS || format == BITSET_SECTIONS || format == PALETTED) {
                assertEquals(0, layout.descriptor(layout.count() - 1) & ChunkLayout.PERSIST, "block entities must stay local");
            }
            for (int i = 0; i < 3; i++) {
                ByteBuf packet = Unpooled.buffer().writeBytes(original, original.readerIndex(), original.readableBytes());
                encoder.encode(packet, layout, sent);
                if (i > 0) assertTrue(packet.readableBytes() < 128);
                assertTrue(peer.writeInbound(packet));
                ByteBuf restored = peer.readInbound();
                try { assertArrayEquals(ByteBufUtil.getBytes(original), ByteBufUtil.getBytes(restored)); }
                finally { restored.release(); }
            }
            assertEquals(3, received.packets());
            assertEquals(sent.hits(), received.hits());
        } finally {
            original.release();
            peer.finishAndReleaseAll();
        }
    }

    @Test void anvilAndBulkRetainTheOriginalCompressedRegion() {
        exchange(ANVIL, Unpooled.buffer().writeByte(33).writeInt(-65).writeInt(80).writeBoolean(true)
                .writeInt(65536).writeInt(4100).writeZero(4100));
        exchange(BULK, Unpooled.buffer().writeByte(38).writeShort(1).writeInt(5000).writeBoolean(true)
                .writeZero(5000).writeInt(-65).writeInt(80).writeInt(65536));
    }

    @Test void interleavedLightWithAndWithoutSky() {
        for (int light : new int[]{2048, 4096}) {
            ByteBuf packet = Unpooled.buffer().writeByte(32).writeInt(-65).writeInt(80).writeBoolean(true).writeByte(1);
            number(packet, 2054 + light + 256).writeByte(4).writeByte(2).writeShort(1);
            number(packet, 256).writeZero(2048 + light + 256).writeZero(370);
            exchange(PALETTED, packet);
        }
    }

    @Test void heightmapBiomesAndSeparateLightArrays() {
        ByteBuf packet = Unpooled.buffer().writeByte(32).writeInt(-65).writeInt(80).writeBoolean(true).writeByte(1);
        packet.writeByte(10).writeShort(0).writeByte(12).writeShort(1).writeByte(65).writeInt(37);
        for (int i = 0; i < 37; i++) packet.writeLong(0x123456789L * i);
        number(packet.writeByte(0), 1024).writeZero(1024);
        number(packet, 2056).writeShort(10).writeByte(4).writeByte(2).writeShort(1);
        number(packet, 256).writeZero(2048).writeZero(384);
        exchange(HEIGHTMAPS, packet);
        ByteBuf light = number(number(Unpooled.buffer().writeByte(35), -65), 80);
        light.writeBoolean(true).writeByte(3).writeByte(1).writeShort(0);
        for (int i = 0; i < 3; i++) number(light, 2048).writeZero(2048);
        exchange(LIGHT_MASKS, light);
    }

    @Test void bitSetSectionsAndCountedLightLists() {
        ByteBuf packet = Unpooled.buffer().writeByte(0x22).writeInt(-65).writeInt(80)
                .writeByte(2).writeLong(0).writeLong(2);
        packet.writeByte(10).writeShort(0).writeByte(12).writeShort(1).writeByte(65).writeInt(37).writeZero(296);
        number(packet.writeByte(0), 1024).writeZero(1024);
        number(packet, 2056).writeShort(10).writeByte(4).writeByte(2).writeShort(1);
        number(packet, 256).writeZero(2048).writeZero(384);
        exchange(BITSET_SECTIONS, packet);
        ByteBuf light = number(number(Unpooled.buffer().writeByte(0x25), -65), 80);
        light.writeBoolean(true).writeByte(1).writeLong(2).writeZero(3).writeByte(1);
        number(light, 2048).writeZero(2048).writeByte(0);
        exchange(BITSET_LIGHT, light);
    }

    @Test void invalidLengthsLeaveOriginalBytesUntouched() {
        ByteBuf packet = Unpooled.buffer().writeByte(38).writeShort(1).writeInt(-1).writeZero(3000);
        try {
            for (ChunkCache.Format format : new ChunkCache.Format[]{BULK, ANVIL, PALETTED, HEIGHTMAPS, LIGHT_MASKS}) {
                assertNull(ChunkLayout.parse(packet, 0, 0, format));
                assertEquals(0, packet.readerIndex());
                assertEquals(3007, packet.writerIndex());
            }
        } finally { packet.release(); }
    }
}
