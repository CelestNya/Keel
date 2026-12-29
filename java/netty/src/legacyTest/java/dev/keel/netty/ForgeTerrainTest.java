package dev.keel.netty;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.chunk.ChunkCache;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.*;

class ForgeTerrainTest {
    private static final int BASE = NativeSession.CAPABILITY_CHUNK_CACHE | NativeSession.CAPABILITY_CHUNK_RETENTION;
    private static final int LAYERS = BASE | NativeSession.CAPABILITY_ANVIL_LAYERS;

    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    private static EmbeddedChannel side(boolean server, int bits) {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        channel.pipeline().addFirst("splitter", new ChannelInboundHandlerAdapter());
        ChunkCache.format(channel, ChunkCache.Format.ANVIL);
        if (bits != 0) {
            KeelSession.activate(channel, bits);
            ChunkCache.install(channel, server, "splitter");
        }
        return channel;
    }

    private static byte[] terrain(boolean wide, boolean sky, boolean add) {
        return terrain(wide, sky, add, 94);
    }

    private static byte[] terrain(boolean wide, boolean sky, boolean add, int seed) {
        int column = 256 + 8 * ((wide ? 18432 : 8192) + (sky ? 2048 : 0)) + (add ? 2048 : 0);
        byte[] data = new byte[5 * column];
        Random random = new Random(seed);
        for (int c = 0; c < 5; c++) {
            int start = column * c;
            for (int j = 0; j < 32768; j++) {
                data[start + j * (wide ? 2 : 1)] = (byte) (random.nextInt(15) == 0 ? 4 : 7);
                if (wide) data[start + j * 2 + 1] = (byte) (j >>> 12);
            }
            for (int j = column - 256; j < column; ++j) data[start + j] = (byte) random.nextInt();
        }
        return data;
    }

    private static ByteBuf bulk(byte[] data, boolean sky, boolean add) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream zlib = new DeflaterOutputStream(bytes)) { zlib.write(data); }
        ByteBuf packet = Unpooled.directBuffer(bytes.size() + 1024).writeShort(42).skipBytes(2)
                .writeByte(38).writeShort(5).writeInt(bytes.size()).writeBoolean(sky).writeBytes(bytes.toByteArray());
        for (int c = 0; c < 5; c++) packet.writeInt(-80 + c).writeInt(99).writeShort(255).writeShort(add ? 4 : 0);
        return packet;
    }

    @Test void singleColumnsPreserveAllMetadataAndSaveStreamBytes() throws Exception {
        int control = singleReplay(false);
        int layers = singleReplay(true);
        System.out.println("Single columns " + control + " -> " + layers);
        assertTrue(layers < control);
    }

    private static int singleReplay(boolean enabled) throws Exception {
        int bits = LAYERS | (enabled ? NativeSession.CAPABILITY_SINGLE_LAYERS : 0);
        EmbeddedChannel server = side(true, bits), client = side(false, bits);
        ByteBuf batch = Unpooled.directBuffer();
        try (NativeSession session = NativeSession.client(1, 6, 20, 24)) {
            for (int mode = 0; mode < 12; mode++) {
                boolean sky = (mode & 1) != 0, full = (mode & 2) != 0;
                boolean wide = mode >= 8, add = mode >= 4 && !wide;
                byte[] columns = terrain(wide, sky, add, 1901 + mode);
                for (int i = 0; i < 5; i++) {
                    int column = columns.length / 5;
                    byte[] raw = java.util.Arrays.copyOfRange(columns, column * i, column * (i + 1) - (full ? 0 : 256));
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    try (DeflaterOutputStream zlib = new DeflaterOutputStream(bytes)) { zlib.write(raw); }
                    ByteBuf packet = Unpooled.directBuffer().writeShort(17).skipBytes(2)
                            .writeByte(33).writeInt(-100 + i).writeInt(mode).writeBoolean(full).writeShort(255)
                            .writeShort(add ? 4 : 0).writeInt(bytes.size()).writeBytes(bytes.toByteArray());
                    int original = packet.readableBytes();
                    ChunkCache.encode(server, packet, 0, 0, ChunkCache.Format.ANVIL);
                    assertEquals(enabled, (packet.getUnsignedShort(15) & 0x1000) != 0);
                    int n = packet.readableBytes();
                    while (n >= 128) {
                        batch.writeByte(n | 128);
                        n >>>= 7;
                    }
                    batch.writeByte(n).writeBytes(packet, packet.readerIndex(), packet.readableBytes());
                    session.write(batch.nioBuffer(), 0, batch.readableBytes());
                    batch.clear();
                    assertTrue(client.writeInbound(packet));
                    ByteBuf decoded = (ByteBuf) client.readInbound();
                    Inflater inflater = new Inflater();
                    try {
                        assertEquals(33, decoded.readUnsignedByte());
                        assertEquals(-100 + i, decoded.readInt());
                        assertEquals(mode, decoded.readInt());
                        assertEquals(full, decoded.readBoolean());
                        assertEquals(255, decoded.readUnsignedShort());
                        assertEquals(add ? 4 : 0, decoded.readUnsignedShort());
                        int length = decoded.readInt();
                        assertEquals(length, decoded.readableBytes());
                        byte[] compressed = new byte[length];
                        decoded.readBytes(compressed);
                        inflater.setInput(compressed);
                        byte[] restored = new byte[raw.length];
                        assertEquals(raw.length, inflater.inflate(restored));
                        assertTrue(inflater.finished());
                        assertEquals(0, inflater.getRemaining());
                        assertArrayEquals(raw, restored);
                        assertEquals(enabled ? original : 0, ChunkCache.stats(client).originalAnvilSize());
                    } finally {
                        inflater.end();
                        decoded.release();
                    }
                }
            }
            return session.pendingWire();
        } finally {
            batch.release();
            server.finish();
            client.finish();
        }
    }

    @Test void regularAddAndWideColumnsSurviveFreshAndCompactRecords() throws Exception {
        for (boolean sky : new boolean[]{true, false}) {
            for (int layout = 0; layout < 3; layout++) {
                boolean add = layout == 1;
                byte[] data = terrain(layout == 2, sky, add);
                EmbeddedChannel server = side(true, LAYERS), client = side(false, LAYERS);
                try {
                    for (int i = 0; i < 2; ++i) {
                        ByteBuf packet = bulk(data, sky, add);
                        int original = packet.readableBytes();
                        ChunkCache.encode(server, packet, 0, 0, ChunkCache.Format.BULK);
                        assertEquals(42, packet.getShort(0));
                        assertEquals(i == 0 ? 0x1000 : 0x3000, packet.getUnsignedShort(15) & 0x3000);
                        assertTrue(packet.readableBytes() < original);
                        assertTrue(client.writeInbound(packet));
                        ByteBuf restored = (ByteBuf) client.readInbound();
                        Inflater inflater = new Inflater();
                        try {
                            assertEquals(38, restored.readUnsignedByte());
                            assertEquals(5, restored.readUnsignedShort());
                            int length = restored.readInt();
                            assertEquals(sky, restored.readBoolean());
                            byte[] compressed = new byte[length];
                            restored.readBytes(compressed);
                            inflater.setInput(compressed);
                            byte[] raw = new byte[data.length];
                            assertEquals(raw.length, inflater.inflate(raw));
                            assertTrue(inflater.finished());
                            assertEquals(0, inflater.getRemaining());
                            assertArrayEquals(data, raw);
                            for (int c = 0; c < 5; ++c) {
                                assertEquals(-80 + c, restored.readInt());
                                assertEquals(99, restored.readInt());
                                assertEquals(255, restored.readUnsignedShort());
                                assertEquals(add ? 4 : 0, restored.readUnsignedShort());
                            }
                            assertFalse(restored.isReadable());
                            assertEquals(original, ChunkCache.stats(client).originalAnvilSize());
                            assertEquals(ChunkCache.stats(server).savedBytes(), ChunkCache.stats(client).savedBytes());
                        } finally {
                            inflater.end();
                            restored.release();
                        }
                    }
                } finally {
                    server.finish();
                    client.finish();
                }
            }
        }
    }

    @Test void compactRevisitsChargeInflatedBytesUntilReadComplete() throws Exception {
        EmbeddedChannel server = side(true, LAYERS), client = side(false, LAYERS);
        byte[] raw = terrain(true, true, false);
        ByteBuf fresh = bulk(raw, true, false);
        ByteBuf revisit = fresh.copy();
        try {
            ChunkCache.encode(server, fresh, 0, 0, ChunkCache.Format.BULK);
            ChunkCache.encode(server, revisit, 0, 0, ChunkCache.Format.BULK);
            assertEquals(0x3000, revisit.getUnsignedShort(13) & 0x3000);
            assertTrue(client.writeInbound(fresh));
            ((ByteBuf) client.readInbound()).release();
            int perRead = (16 << 20) / (raw.length + revisit.getInt(5));
            for (int pass = 0; pass < 2; ++pass) {
                if (pass > 0) client.pipeline().fireChannelReadComplete();
                for (int i = 0; i < perRead; i++) {
                    client.pipeline().fireChannelRead(revisit.copy());
                    client.checkException();
                    ((ByteBuf) client.readInbound()).release();
                }
            }
            client.pipeline().fireChannelRead(revisit.copy());
            assertThrows(CorruptedFrameException.class, client::checkException);
            assertFalse(client.isOpen());
        } finally {
            revisit.release();
            server.finish();
            client.finish();
        }
    }

    @Test void unnegotiatedLayersKeepZlibAndRejectLayerRecords() throws Exception {
        EmbeddedChannel server = side(true, BASE), client = side(false, BASE);
        ByteBuf packet = bulk(terrain(false, true, false), true, false);
        ByteBuf expected = packet.copy();
        try {
            ChunkCache.encode(server, packet, 0, 0, ChunkCache.Format.BULK);
            assertEquals(0, packet.getUnsignedShort(15) & 0x1000);
            assertTrue(client.writeInbound(packet));
            ByteBuf restored = (ByteBuf) client.readInbound();
            try { assertEquals(expected, restored); } finally { restored.release(); }
            ByteBuf invalid = Unpooled.buffer().writeInt(-1).writeByte(15).writeInt(1024).writeInt(0).writeShort(0x1001);
            assertThrows(CorruptedFrameException.class, () -> client.writeInbound(invalid));
            assertFalse(client.isOpen());
        } finally {
            expected.release();
            server.finish();
            client.finish();
        }
    }
}
