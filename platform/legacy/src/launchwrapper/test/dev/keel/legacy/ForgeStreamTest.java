package dev.keel.legacy;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.ForgeTerrain;
import dev.keel.netty.KeelSession;
import dev.keel.netty.TrafficFeed;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PlayCompression;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.MessageToByteEncoder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise both actual game Netty versions, including the last vanilla and first Keel packets in one read. */
class ForgeStreamTest {
    private static final boolean ANVIL = LegacyPackets.TERRAIN == ChunkCache.Format.ANVIL;

    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    private static int prefix(int n) { return n < 128 ? 1 : n < 16384 ? 2 : 3; }

    private static EmbeddedChannel side() {
        // Netty 4.0 installs a terminal inbound handler at construction.
        ChannelInboundHandlerAdapter terminal = new ChannelInboundHandlerAdapter();
        EmbeddedChannel ch = new EmbeddedChannel(terminal);
        String anchor = ch.pipeline().context(terminal).name();
        ChunkCache.format(ch, LegacyPackets.TERRAIN);
        ch.pipeline().addBefore(anchor, "splitter", new ByteToMessageDecoder() {
            @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                int n = 0;
                for (int i = 0; i < in.readableBytes() && i < 3; i++) {
                    int b = in.getUnsignedByte(in.readerIndex() + i);
                    n |= (b & 127) << (7 * i);
                    if (b >= 128) continue;
                    if (in.readableBytes() > n + i) {
                        in.skipBytes(i + 1);
                        out.add(in.readBytes(n));
                    }
                    return;
                }
            }
        });
        if (!ANVIL) ch.pipeline().addBefore(anchor, "decompress", new ByteToMessageDecoder() {
            @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
                assertEquals(0, in.readByte());
                out.add(in.readBytes(in.readableBytes()));
            }
        });
        ch.pipeline().addBefore(anchor, "decoder", new ChannelInboundHandlerAdapter());
        ch.pipeline().addBefore(anchor, "prepender", new MessageToByteEncoder<ByteBuf>() {
            @Override protected void encode(ChannelHandlerContext ctx, ByteBuf in, ByteBuf out) {
                int n = in.readableBytes();
                while (n >= 128) {
                    out.writeByte(n | 128);
                    n >>>= 7;
                }
                out.writeByte(n).writeBytes(in);
            }
        });
        if (!ANVIL) ch.pipeline().addBefore(anchor, "compress", new MessageToByteEncoder<ByteBuf>() {
            @Override protected void encode(ChannelHandlerContext ctx, ByteBuf in, ByteBuf out) {
                assertTrue(in.readableBytes() < 256);
                out.writeByte(0).writeBytes(in);
            }
        });
        ch.pipeline().addBefore(anchor, "encoder", new ChannelInboundHandlerAdapter());
        return ch;
    }

    private static ByteBuf register(boolean server) {
        ByteBuf buf = Unpooled.buffer().writeByte(ANVIL ? (server ? 63 : 23) : (server ? 24 : 9));
        buf.writeByte(8).writeBytes("REGISTER".getBytes(StandardCharsets.US_ASCII));
        if (ANVIL) buf.writeShort(10);
        return buf.writeBytes("FML|HS\0FML".getBytes(StandardCharsets.US_ASCII));
    }

    private static int register(EmbeddedChannel server, EmbeddedChannel client) {
        ForgeTerrain a = ForgeTerrain.start(server, true, KeelConfig.LEGACY_DEFAULTS);
        ForgeTerrain b = ForgeTerrain.start(client, false, KeelConfig.LEGACY_DEFAULTS);
        ByteBuf offer = register(true), reply = register(false);
        int original = offer.readableBytes() + reply.readableBytes();
        try {
            a.payload(server, offer, true);
            b.payload(client, offer, false);
            b.payload(client, reply, true);
            a.payload(server, reply, false);
            return offer.readableBytes() + reply.readableBytes() - original;
        } finally {
            offer.release();
            reply.release();
        }
    }

    private static int transfer(EmbeddedChannel from, EmbeddedChannel to) {
        from.runPendingTasks();
        ByteBuf bytes = Unpooled.buffer();
        for (ByteBuf packet; (packet = (ByteBuf) from.readOutbound()) != null;) {
            bytes.writeBytes(packet);
            packet.release();
        }
        int size = bytes.readableBytes();
        assertTrue(size > 0);
        to.writeInbound(bytes.readBytes(1));
        to.writeInbound(bytes);
        return size;
    }

    private static void receive(EmbeddedChannel to, byte[] expected) {
        ByteBuf in = (ByteBuf) to.readInbound();
        assertNotNull(in);
        try {
            byte[] bytes = new byte[in.readableBytes()];
            in.readBytes(bytes);
            assertArrayEquals(expected, bytes);
        } finally { in.release(); }
    }

    @Test void missingCodecFallsBackToTerrain() {
        EmbeddedChannel server = side(), client = side();
        try {
            client.pipeline().remove("decoder");
            register(server, client);
            assertTrue(KeelSession.supports(server, NativeSession.CAPABILITY_CHUNK_CACHE));
            assertNull(server.pipeline().get("keel_forge"));
            assertNull(client.pipeline().get("keel_forge"));
            assertNull(client.readOutbound());
        } finally {
            client.finish();
            server.finish();
        }
    }

    @Test void oldTerrainAndHudPeersKeepVanillaFraming() {
        for (boolean server : new boolean[]{true, false}) {
            EmbeddedChannel ch = side();
            ForgeTerrain negotiation = ForgeTerrain.start(ch, server, KeelConfig.LEGACY_DEFAULTS);
            ByteBuf offer = register(true), reply = register(false);
            try {
                ByteBuf old = server ? reply : offer;
                old.writeBytes((server ? "\0Keel|HC1\0Keel|TC13" : "\0Keel|HS1\0Keel|TS13")
                        .getBytes(StandardCharsets.US_ASCII));
                if (ANVIL) old.setShort(10, old.readableBytes() - 12);
                negotiation.payload(ch, offer, server);
                negotiation.payload(ch, reply, !server);
                ch.runPendingTasks();
                assertTrue(KeelSession.supports(ch, NativeSession.CAPABILITY_SERVER_TRAFFIC));
                assertTrue(KeelSession.supports(ch, NativeSession.CAPABILITY_CHUNK_CACHE));
                assertNull(ch.pipeline().get("keel_forge"));
                assertNull(ch.readOutbound());
            } finally {
                offer.release();
                reply.release();
                ch.finish();
            }
        }
    }

    @Test void incompatibleWindowsKeepVanillaCompression() {
        EmbeddedChannel server = side(), client = side();
        ForgeTerrain a = ForgeTerrain.start(server, true, KeelConfig.LEGACY_DEFAULTS);
        ForgeTerrain b = ForgeTerrain.start(client, false, KeelConfig.LEGACY_DEFAULTS);
        ByteBuf offer = register(true), reply = register(false);
        try {
            a.payload(server, offer, true);
            // A 128 MiB window exceeds the default 16 MiB receiver limit.
            offer.setByte(offer.writerIndex() - 21, 'R');
            b.payload(client, offer, false);
            b.payload(client, reply, true);
            a.payload(server, reply, false);
            client.runPendingTasks();
            assertNull(client.readOutbound());
            assertNull(client.pipeline().get("keel_forge"));
            assertNull(server.pipeline().get("keel_forge"));
            assertTrue(KeelSession.supports(server, NativeSession.CAPABILITY_CHUNK_CACHE));
        } finally {
            offer.release();
            reply.release();
            client.finish();
            server.finish();
        }
    }

    @Test void compareAgainstTerrainOnlyTcp() {
        EmbeddedChannel server = side(), client = side();
        Deflater zip = new Deflater();
        try {
            // Only the new REGISTER suffixes differ from terrain + HUD peers.
            int wire = register(server, client) - 2 * (9 + 10);
            byte[] early = {1, 2, 3};
            server.writeOutbound(Unpooled.wrappedBuffer(early));
            wire += transfer(client, server);
            assertTrue(KeelSession.supports(server, NativeSession.CAPABILITY_PLAY));
            int baseline = 0;
            Random random = new Random(711);
            byte[][] machines = new byte[32][512];
            for (byte[] machine : machines) {
                random.nextBytes(machine);
                machine[0] = 42;
            }
            for (int tick = 0; tick < 64; tick++) {
                for (byte[] machine : machines) {
                    machine[31] = (byte) tick;
                    if (ANVIL) baseline += prefix(machine.length) + machine.length;
                    else {
                        zip.reset();
                        zip.setInput(machine);
                        zip.finish();
                        int n = zip.deflate(new byte[1024]) + prefix(machine.length);
                        assertTrue(zip.finished());
                        baseline += n + prefix(n);
                    }
                    // Isolate stream compression from play transforms.
                    server.write(Unpooled.copiedBuffer(machine));
                }
                server.flush();
                wire += transfer(server, client);
                if (tick == 0) {
                    receive(client, early);
                    wire -= ANVIL ? 4 : 5;
                }
                for (byte[] machine : machines) receive(client, machine);
            }
            System.out.printf("anvil=%s terrain=%d stream=%d%n", ANVIL, baseline, wire);
            assertTrue(wire < baseline);
            assertTrue(KeelSession.supports(client, NativeSession.CAPABILITY_UPDATE_DELTA));
            assertNull(client.pipeline().get("compress"));
            assertNull(server.pipeline().get("decompress"));
            for (int i = 0; i < 3; i++) {
                client.writeOutbound(Unpooled.wrappedBuffer(early));
                transfer(client, server);
                receive(server, early);
                byte[] machine = machines[0];
                machine[47]++;
                ByteBuf update = Unpooled.buffer().writeBytes(machine);
                PlayCompression.encode(server, "block_entity_data", update);
                if (i == 2) assertTrue(update.readableBytes() < 10);
                server.writeOutbound(update);
                transfer(server, client);
                receive(client, machine);
            }
            TrafficFeed.view(client, true);
            transfer(client, server);
            assertNull(server.readInbound());
            byte[] large = new byte[700000];
            random.nextBytes(large);
            large[0] = 15;
            server.writeOutbound(Unpooled.wrappedBuffer(large));
            transfer(server, client);
            receive(client, large);
            assertNull(client.readInbound());
        } finally {
            zip.end();
            client.finish();
            server.finish();
        }
    }
}
