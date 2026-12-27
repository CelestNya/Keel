package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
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

    private static ByteBuf registration(boolean server) {
        return Unpooled.buffer().writeByte(server ? 63 : 23).writeByte(8).writeBytes(new byte[]{
                'R', 'E', 'G', 'I', 'S', 'T', 'E', 'R', 0, 10, 'F', 'M', 'L', '|', 'H', 'S', 0, 'F', 'M', 'L'});
    }

    @Test void tcpNeedsAnOfferAndADistinctReply() {
        EmbeddedChannel server = side(true, 0), client = side(false, 0);
        ByteBuf offer = registration(true), reply = registration(false);
        try {
            ForgeTerrain a = ForgeTerrain.start(server, true, KeelConfig.LEGACY_DEFAULTS);
            ForgeTerrain b = ForgeTerrain.start(client, false, KeelConfig.LEGACY_DEFAULTS);
            b.payload(client, reply, true);
            assertEquals(22, reply.readableBytes());
            a.payload(server, offer, true);
            assertEquals(offer.readableBytes() - 12, offer.getUnsignedShort(10));
            a.payload(server, reply, false);
            assertFalse(KeelSession.active(server));
            b.payload(client, offer, false);
            assertFalse(KeelSession.active(client));
            b.payload(client, reply, true);
            assertTrue(KeelSession.supports(client, LAYERS));
            int last = reply.writerIndex() - 1;
            byte flags = reply.getByte(last);
            reply.setByte(last, '9');
            a.payload(server, reply, false);
            assertFalse(KeelSession.active(server));
            reply.setByte(last, flags);
            a.payload(server, reply, false);
            assertTrue(KeelSession.supports(server, LAYERS));
            assertTrue(KeelSession.supports(server, NativeSession.CAPABILITY_SERVER_TRAFFIC));
            assertTrue(KeelSession.supports(client, NativeSession.CAPABILITY_SERVER_TRAFFIC));
            assertFalse(KeelSession.supports(server, NativeSession.CAPABILITY_PLAY));
        } finally {
            offer.release();
            reply.release();
            server.finish();
            client.finish();
        }
    }

    @Test void oldForgePeersKeepTerrainWithoutReceivingHudFrames() {
        for (boolean server : new boolean[]{true, false}) {
            EmbeddedChannel channel = side(server, 0);
            ByteBuf offer = registration(true), reply = registration(false);
            try {
                ForgeTerrain negotiation = ForgeTerrain.start(channel, server, KeelConfig.LEGACY_DEFAULTS);
                ByteBuf old = server ? reply : offer;
                old.writeBytes((server ? "\0Keel|TC11" : "\0Keel|TS11").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                old.setShort(10, old.readableBytes() - 12);
                negotiation.payload(channel, offer, server);
                negotiation.payload(channel, reply, !server);
                assertTrue(KeelSession.supports(channel, LAYERS));
                assertFalse(KeelSession.supports(channel, NativeSession.CAPABILITY_SERVER_TRAFFIC));
                assertNull(channel.pipeline().get(TrafficFeed.class));
                assertNull(TrafficFeed.view(channel, true));
                assertNull(channel.readOutbound());
                if (!server) assertEquals(32, reply.readableBytes());
            } finally {
                offer.release();
                reply.release();
                channel.finish();
            }
        }
    }

    private static void feedPipeline(EmbeddedChannel channel, boolean compression) {
        channel.pipeline().addLast("prepender", new ChannelInboundHandlerAdapter());
        if (compression) {
            channel.pipeline().addAfter("splitter", "decompress", new ChannelInboundHandlerAdapter());
            channel.pipeline().addLast("compress", new ChannelInboundHandlerAdapter());
        }
        channel.pipeline().addLast("encoder", new ChannelInboundHandlerAdapter());
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to, boolean compression, int body) {
        ByteBuf frame = (ByteBuf) from.readOutbound();
        assertNotNull(frame);
        if (!compression) assertEquals(body, frame.readUnsignedByte());
        assertEquals(body, frame.readableBytes());
        assertFalse(to.writeInbound(frame));
    }

    @Test void forgeHudUsesVanillaPacketCompressionWhenPresent() {
        for (boolean compression : new boolean[]{true, false}) {
            EmbeddedChannel server = side(true, 0), client = side(false, 0);
            ByteBuf offer = registration(true), reply = registration(false);
            try {
                feedPipeline(server, compression);
                feedPipeline(client, compression);
                ForgeTerrain a = ForgeTerrain.start(server, true, KeelConfig.LEGACY_DEFAULTS);
                ForgeTerrain b = ForgeTerrain.start(client, false, KeelConfig.LEGACY_DEFAULTS);
                a.payload(server, offer, true);
                b.payload(client, offer, false);
                b.payload(client, reply, true);
                a.payload(server, reply, false);
                if (compression) {
                    java.util.List<String> names = server.pipeline().names();
                    assertTrue(names.indexOf("decompress") < names.indexOf("keel_traffic"));
                }
                assertNull(TrafficFeed.view(client, true));
                transfer(client, server, compression, 6);
                ServerTraffic.Snapshot totals = new ServerTraffic.Snapshot(3, 2, 11, 22, 33, 44, 55, 66);
                TrafficFeed.publish(server, false, totals);
                assertNull(server.readOutbound());
                TrafficFeed.publish(server, true, totals);
                transfer(server, client, compression, 61);
                assertEquals(22, TrafficFeed.view(client, true).tx);
                TrafficFeed.publish(server, false, totals);
                transfer(server, client, compression, 5);
                assertNull(TrafficFeed.view(client, true));
            } finally {
                offer.release();
                reply.release();
                server.finish();
                client.finish();
            }
        }
    }

    private static byte[] terrain(boolean wide, boolean sky, boolean add) {
        int column = 256 + 8 * ((wide ? 18432 : 8192) + (sky ? 2048 : 0)) + (add ? 2048 : 0);
        byte[] data = new byte[5 * column];
        Random random = new Random(94);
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
                            assertEquals(original, ChunkCache.stats(client).originalBulkSize());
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

    @Test void unnegotiatedClientsRejectLayersAndOldSendersKeepZlib() throws Exception {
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
