package dev.keel.netty;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.chunk.storage.TerrainStore;
import dev.keel.netty.play.PayloadCache;
import dev.keel.netty.play.PlayCompression;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlayExtensionsTest {
    private static final int FEATURES = NativeSession.CAPABILITY_PLAY | NativeSession.CAPABILITY_PAYLOAD_INDEX
            | NativeSession.CAPABILITY_PAYLOAD_CACHE;
    private static final Set<String> ALLOWED = Collections.singleton("test:public");
    @TempDir Path directory;

    private static EmbeddedChannel channel(boolean server, int bits) {
        return channel(server, bits, false);
    }

    private static EmbeddedChannel channel(boolean server, int bits, boolean legacy) {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("splitter", new ChannelInboundHandlerAdapter());
        channel.pipeline().addLast("prepender", new ChannelOutboundHandlerAdapter());
        KeelSession.activate(channel, bits);
        if (legacy) ConnectionMetrics.install(channel, server).legacyPayloads();
        PlayCompression.install(channel, server, "splitter");
        return channel;
    }

    @Test void legacyPublicChannelsRequireAnExactCaseSensitiveOptIn() throws Exception {
        Set<String> allowed = Collections.singleton("legacy:Public|Data");
        EmbeddedChannel client = channel(false, FEATURES, true);
        EmbeddedChannel server = channel(true, FEATURES, true);
        try {
            PayloadCache.of(client).start(client, directory, "legacy", allowed);
            CompletableFuture<Void> done = new CompletableFuture<>();
            new TerrainStore(directory, "barrier").load(ignored -> done.complete(null));
            done.get(5, TimeUnit.SECONDS);
            client.runPendingTasks();
            byte[] data = payload(8192);
            byte[] name = "Public|Data".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, data, 2, name.length);
            data[2] = 'p';
            remember(client, data);
            assertNull(client.readOutbound());
            data[2] = 'P';
            remember(client, data);
            offer(client, server);
            ByteBuf packet = Unpooled.buffer().writeBytes(data);
            assertFalse(PayloadCache.of(server).encode(packet, Collections.singleton("legacy:public|data")));
            assertTrue(PayloadCache.of(server).encode(packet, allowed));
            restore(client, data, packet);
        } finally {
            server.finishAndReleaseAll();
            client.finishAndReleaseAll();
            load("barrier").finishAndReleaseAll();
        }
    }

    private EmbeddedChannel load(String scope) throws Exception {
        EmbeddedChannel client = channel(false, FEATURES);
        PayloadCache.of(client).start(client, directory, scope, ALLOWED);
        // The cache worker is serial. A subsequent read completes after the callback is queued.
        CompletableFuture<Void> done = new CompletableFuture<>();
        new TerrainStore(directory, "barrier").load(ignored -> done.complete(null));
        done.get(5, TimeUnit.SECONDS);
        client.runPendingTasks();
        return client;
    }

    private static byte[] payload(int size) {
        byte[] data = new byte[size];
        new Random(52).nextBytes(data);
        byte[] name = "test:public".getBytes(StandardCharsets.US_ASCII);
        data[0] = 23;
        data[1] = (byte) name.length;
        System.arraycopy(name, 0, data, 2, name.length);
        return data;
    }

    private static void offer(EmbeddedChannel client, EmbeddedChannel server) {
        ByteBuf frame = client.readOutbound();
        assertNotNull(frame);
        while (frame.readByte() < 0) { /* length prefix */ }
        assertFalse(server.writeInbound(frame));
    }

    private static void remember(EmbeddedChannel client, byte[] data) {
        ByteBuf buf = Unpooled.wrappedBuffer(data);
        try {
            buf.skipBytes(data.length);
            PayloadCache.of(client).remember(client, buf, 0, data.length);
        } finally {
            buf.release();
        }
    }

    private static void restore(EmbeddedChannel client, byte[] data, ByteBuf packet) {
        assertTrue(client.writeInbound(packet));
        ByteBuf decoded = client.readInbound();
        try { assertArrayEquals(data, ByteBufUtil.getBytes(decoded)); }
        finally { decoded.release(); }
    }

    @Test void publicBlocksSurviveReconnectAndPartialEdits() throws Exception {
        byte[] data = payload(24576 + 312);
        for (int round = 0; round < 2; round++) {
            EmbeddedChannel client = load("server/a");
            EmbeddedChannel server = channel(true, FEATURES);
            try {
                PayloadCache cache = PayloadCache.of(server);
                if (round == 0) {
                    assertNull(client.readOutbound());
                    remember(client, data);
                }
                offer(client, server);
                byte[] edited = data.clone();
                edited[8310]++;
                ByteBuf packet = Unpooled.directBuffer().writeInt(15).skipBytes(4).writeBytes(edited);
                assertTrue(cache.encode(packet, ALLOWED));
                assertTrue(packet.readableBytes() < 4200);
                restore(client, edited, packet);
                assertEquals(6, cache.hits());
                assertEquals(cache.saved(), PayloadCache.of(client).saved());
                packet = Unpooled.buffer().writeBytes(data);
                assertFalse(cache.encode(packet, Collections.singleton("test:other")));
                packet.setByte(5, 'q');
                assertFalse(cache.encode(packet, ALLOWED));
                packet.release();
            } finally {
                server.finishAndReleaseAll();
                client.finishAndReleaseAll();
                assertNull(PayloadCache.of(client));
            }
        }
        EmbeddedChannel other = load("server/b");
        assertNull(other.readOutbound());
        other.finishAndReleaseAll();
    }

    @Test void corruptionFallsBackToColdAndOnly128BlocksCanBePinned() throws Exception {
        EmbeddedChannel client = load("a");
        byte[] data = payload(1 << 20);
        remember(client, data);
        assertEquals(4096 + 5, PayloadCache.of(client).uploaded());
        client.finishAndReleaseAll();
        EmbeddedChannel warm = load("a");
        assertEquals(4101, PayloadCache.of(warm).uploaded());
        warm.finishAndReleaseAll();
        try (java.util.stream.Stream<Path> files = Files.list(directory.resolve("public"))) {
            Path file = files.findFirst().get();
            assertTrue(Files.size(file) < 540000);
            Files.write(file, new byte[1]);
        }
        EmbeddedChannel cold = load("a");
        assertNull(cold.readOutbound());
        remember(cold, data);
        assertEquals(4101, PayloadCache.of(cold).uploaded());
        cold.finishAndReleaseAll();
        load("barrier").finishAndReleaseAll();
    }

    @Test void rejectsBadReferencesAndOversizedOffers() {
        for (boolean server : new boolean[]{false, true}) {
            EmbeddedChannel channel = channel(server, FEATURES);
            ByteBuf bad = Unpooled.buffer().writeInt(0xfeffffff).writeByte(15);
            if (server) bad.writeZero(129 * 32);
            else bad.writeInt(4096).writeInt(0).writeByte(1);
            assertThrows(CorruptedFrameException.class, () -> channel.writeInbound(bad));
            assertFalse(channel.isOpen());
            channel.finishAndReleaseAll();
        }
    }

    @Test void fullStaleCacheCanBeReplacedOnTheNextVisit() throws Exception {
        EmbeddedChannel client = load("refresh");
        byte[] data = payload(512 << 10);
        remember(client, data);
        client.finishAndReleaseAll();
        EmbeddedChannel stale = load("refresh");
        assertEquals(4101, PayloadCache.of(stale).uploaded());
        data[100]++;
        remember(stale, data);
        stale.finishAndReleaseAll();
        EmbeddedChannel replacement = load("refresh");
        assertEquals(0, PayloadCache.of(replacement).uploaded());
        replacement.finishAndReleaseAll();
    }

    @Test void rejectsCorruptPayloadAndNeverCachesUnknownChannels() throws Exception {
        EmbeddedChannel client = load("crc");
        EmbeddedChannel server = channel(true, FEATURES);
        try {
            byte[] bytes = payload(8192);
            bytes[2] = 'q';
            remember(client, bytes);
            assertNull(client.readOutbound());
            bytes[2] = 't';
            remember(client, bytes);
            offer(client, server);
            ByteBuf packet = Unpooled.buffer().writeBytes(bytes);
            assertTrue(PayloadCache.of(server).encode(packet, ALLOWED));
            packet.setInt(9, packet.getInt(9) ^ 1);
            assertThrows(CorruptedFrameException.class, () -> client.writeInbound(packet));
            assertFalse(client.isOpen());
            assertNull(client.readInbound());
        } finally {
            client.finishAndReleaseAll();
            server.finishAndReleaseAll();
            load("barrier").finishAndReleaseAll();
        }
    }

    @Test void repeatedMetadataAndBlockUpdatesPassThroughUnchanged() {
        EmbeddedChannel client = channel(false, FEATURES);
        EmbeddedChannel server = channel(true, FEATURES);
        try {
            for (String name : new String[]{"set_entity_data", "block_entity_data"}) {
                byte[] bytes = new byte[340];
                bytes[0] = 22;
                for (int i = 0; i < 8; i++) {
                    bytes[bytes.length - 1]++;
                    ByteBuf packet = Unpooled.buffer().writeShort(42).skipBytes(2).writeBytes(bytes);
                    PlayCompression.encode(server, name, packet);
                    assertArrayEquals(bytes, ByteBufUtil.getBytes(packet));
                    restore(client, bytes, packet);
                }
            }
        } finally {
            server.finishAndReleaseAll();
            client.finishAndReleaseAll();
        }
    }

    @Test void legacyNegotiationDoesNotInstallExtensions() {
        EmbeddedChannel legacy = channel(true, NativeSession.CAPABILITY_PLAY);
        assertNull(PayloadCache.of(legacy));
        ByteBuf packet = Unpooled.buffer().writeByte(42).writeZero(512);
        for (int i = 0; i < 4; i++) PlayCompression.encode(legacy, "block_entity_data", packet);
        assertEquals(513, packet.readableBytes());
        packet.release();
        legacy.finishAndReleaseAll();
    }
}
