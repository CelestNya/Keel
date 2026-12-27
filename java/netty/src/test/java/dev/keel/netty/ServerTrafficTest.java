package dev.keel.netty;

import dev.keel.core.nativeio.NativeSession;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.protobuf.ProtobufVarint32FrameDecoder;
import io.netty.handler.codec.protobuf.ProtobufVarint32LengthFieldPrepender;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServerTrafficTest {
    @Test void sumsBothDirectionsAndKeepsDisconnectedSessionsExactlyOnce() {
        EmbeddedChannel keel = new EmbeddedChannel();
        EmbeddedChannel vanilla = new EmbeddedChannel();
        ByteBuf packet = Unpooled.buffer().writeZero(100);
        try {
            ServerTraffic server = new ServerTraffic();
            ConnectionMetrics metrics = ConnectionMetrics.install(keel, true, true);
            KeelSession.activate(keel, 0);
            server.joined(metrics);
            server.joined(metrics);
            server.joined(ConnectionMetrics.install(vanilla, true, true));
            server.sample(0);
            metrics.packetReceived("hello", packet, 0, 10);
            metrics.packetSent("login_finished", packet, 0, 20);
            metrics.packetReceived("move", packet, 0, 30);
            metrics.packetSent("chunk", packet, 0, 100);
            keel.writeOutbound(packet.retainedSlice(0, 50));
            keel.writeInbound(packet.retainedSlice(0, 17));
            vanilla.writeOutbound(packet.retainedSlice(0, 70));
            vanilla.writeInbound(packet.retainedSlice(0, 60));
            ServerTraffic.Snapshot sample = server.sample(1000);
            assertEquals(2, sample.online);
            assertEquals(1, sample.optimized);
            assertEquals(120, sample.tx);
            assertEquals(77, sample.rx);
            assertEquals(70 + 4 + 22 + 102, sample.vanillaTx);
            assertEquals(60 + 11 + 32, sample.vanillaRx);
            assertEquals(197, sample.rate);
            assertEquals(sample.vanillaRx + sample.vanillaTx, sample.vanillaRate);

            keel.close();
            assertEquals(1, server.sample(2000).online);
            vanilla.close();
            assertEquals(0, server.sample(3000).online);
            ServerTraffic.Snapshot closed = server.sample(4000);
            assertEquals(sample.tx, closed.tx);
            assertEquals(sample.vanillaRx, closed.vanillaRx);
            assertEquals(0, new ServerTraffic().sample(4000).tx);
        } finally {
            keel.finishAndReleaseAll();
            vanilla.finishAndReleaseAll();
            packet.release();
        }
    }

    private static EmbeddedChannel channel(boolean server, int features) {
        EmbeddedChannel channel = new EmbeddedChannel();
        KeelSession.activate(channel, features);
        channel.pipeline().addLast("splitter", new ProtobufVarint32FrameDecoder());
        channel.pipeline().addLast("prepender", new ProtobufVarint32LengthFieldPrepender());
        TrafficFeed.install(channel, server);
        return channel;
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to, int size) {
        ByteBuf frame = from.readOutbound();
        assertEquals(size, frame.readableBytes());
        assertFalse(to.writeInbound(frame));
    }

    @Test void onlySubscribedOperatorsReceiveUpdatesAndRevocationIsPrompt() {
        EmbeddedChannel client = channel(false, NativeSession.CAPABILITY_SERVER_TRAFFIC);
        EmbeddedChannel server = channel(true, NativeSession.CAPABILITY_SERVER_TRAFFIC);
        ServerTraffic.Snapshot stats = new ServerTraffic.Snapshot(3, 2, 11, 1L << 35, 25, 1L << 38, 7, 9);
        try {
            TrafficFeed.publish(server, true, stats);
            assertNull(server.readOutbound());
            assertNull(TrafficFeed.view(client, true));
            transfer(client, server, 7);
            TrafficFeed.publish(server, false, stats);
            assertNull(server.readOutbound());
            TrafficFeed.publish(server, true, stats);
            transfer(server, client, 62);
            ServerTraffic.Snapshot received = TrafficFeed.view(client, true);
            assertEquals(stats.tx, received.tx);
            assertEquals(stats.vanillaTx, received.vanillaTx);
            assertEquals(stats.optimized, received.optimized);
            assertEquals(stats.rate, received.rate);
            assertNull(client.readOutbound());
            for (int i = 0; i < 4; i++) TrafficFeed.publish(server, true, stats);
            assertNull(server.readOutbound());
            TrafficFeed.publish(server, true, stats);
            transfer(server, client, 62);
            TrafficFeed.publish(server, false, stats);
            transfer(server, client, 6);
            assertNull(TrafficFeed.view(client, true));
            TrafficFeed.publish(server, true, stats);
            transfer(server, client, 62);
            assertNull(TrafficFeed.view(client, false));
            transfer(client, server, 7);
            TrafficFeed.publish(server, true, stats);
            assertNull(server.readOutbound());
        } finally {
            client.finishAndReleaseAll();
            server.finishAndReleaseAll();
        }
    }

    @Test void requiresNegotiationAndValidatesServerboundToggles() {
        EmbeddedChannel old = channel(false, 0);
        EmbeddedChannel server = channel(true, NativeSession.CAPABILITY_SERVER_TRAFFIC);
        try {
            assertNull(TrafficFeed.view(old, true));
            assertNull(old.readOutbound());
            assertThrows(CorruptedFrameException.class, () -> server.writeInbound(
                    Unpooled.buffer().writeByte(6).writeInt(0xfdffffff).writeByte(15).writeByte(2)));
        } finally {
            old.finishAndReleaseAll();
            server.finishAndReleaseAll();
        }
    }
}
