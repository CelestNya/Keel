package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import dev.keel.netty.NettyTransport;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.AttributeKey;

import java.net.InetSocketAddress;

/** One metrics instance for each remote channel, including vanilla fallback. */
public final class StreamTotals {
    private static final AttributeKey<LegacyPackets> KEY = NettyTransport.key("keel:legacy_packets");
    static final java.util.Set<LegacyPackets> servers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static volatile ConnectionMetrics client;
    static volatile Channel clientChannel;

    private StreamTotals() {}

    static LegacyPackets of(Channel channel) { return channel.attr(KEY).get(); }

    public static void install(ChannelHandlerContext ctx) {
        Channel channel = ctx.channel();
        if (!(channel.remoteAddress() instanceof InetSocketAddress) || of(channel) != null) return;
        boolean server = channel instanceof QuicChannel ? ((QuicChannel) channel).serverSide() : channel.parent() != null;
        ConnectionMetrics metrics = ConnectionMetrics.install(channel, server, true);
        LegacyPackets packets = new LegacyPackets(metrics);
        //? if launchwrapper {
        /*metrics.legacyPayloads();
        packets.negotiation = dev.keel.netty.ForgeUpgrade.start(channel, server,
                server ? LegacyNetwork.settings() : LegacyNetwork.clientSettings());
        *///?}
        channel.attr(KEY).set(packets);
        if (server) servers.add(packets);
        ChunkCache.format(channel, LegacyPackets.TERRAIN);
        KeelSession.installPacketHandlers(channel, server, "splitter");
        channel.closeFuture().addListener(done -> {
            servers.remove(packets);
            if (client == metrics) client = null;
            if (clientChannel == channel) clientChannel = null;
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
