package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.NettyTransport;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import dev.keel.netty.play.PlayCompression;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.AttributeKey;

import java.net.InetSocketAddress;

/** One metrics instance for each remote channel, including vanilla fallback. */
public final class StreamTotals {
    private static final AttributeKey<LegacyPackets> KEY = NettyTransport.key("keel:legacy_packets");
    static final java.util.Set<LegacyPackets> servers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static volatile ConnectionMetrics client;

    private StreamTotals() {}

    static LegacyPackets of(Channel channel) { return channel.attr(KEY).get(); }

    public static void install(ChannelHandlerContext ctx) {
        Channel channel = ctx.channel();
        if (!(channel.remoteAddress() instanceof InetSocketAddress) || of(channel) != null) return;
        boolean server = channel instanceof QuicChannel ? ((QuicChannel) channel).serverSide() : channel.parent() != null;
        ConnectionMetrics metrics = ConnectionMetrics.install(channel, server, true);
        //? if <1.13 {
        /*metrics.legacyPayloads();
        *///?}
        LegacyPackets packets = new LegacyPackets(metrics);
        //? if <1.13 {
        /*packets.negotiation = dev.keel.netty.ForgeTerrain.start(channel, server, LegacyNetwork.settings());
        *///?}
        channel.attr(KEY).set(packets);
        if (server) servers.add(packets);
        //? if <1.8 {
        /*ChunkCache.format(channel, ChunkCache.Format.ANVIL);
        *///?} else if <1.13 {
        /*ChunkCache.format(channel, ChunkCache.Format.PALETTED);
        *///?} else {
        ChunkCache.format(channel, ChunkCache.Format.HEIGHTMAPS);
        //?}
        ChunkCache.install(channel, server, "splitter");
        PlayCompression.install(channel, server, "splitter");
        dev.keel.netty.TrafficFeed.install(channel, server);
        channel.closeFuture().addListener(done -> {
            servers.remove(packets);
            if (client == metrics) client = null;
            report(metrics.transport(), metrics.streamBytesSent(), metrics.streamBytesReceived());
            ChunkStats chunks = packets.chunks;
            if (chunks != null && chunks.packets() > 0) {
                KeelLog.info("Keel terrain: " + chunks.packets() + " transformed, " + TrafficFormat.chunks(chunks));
            }
        });
    }

    private static void report(String transport, long sent, long received) {
        // Skip short status pings in the disconnect summary.
        if (sent + received >= 16384) {
            KeelLog.info(transport + " stream bytes: sent=" + sent + ", received=" + received);
        }
    }
}
