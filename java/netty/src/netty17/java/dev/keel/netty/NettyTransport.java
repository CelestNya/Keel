package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.handler.flush.FlushConsolidationHandler;
import io.netty.util.AttributeKey;

/** Minecraft 1.7.10 on Netty 4.1: gather capable, fixed entity IDs and launchwrapper registration. */
public final class NettyTransport {
    static final boolean CAN_GATHER = true;
    public static final boolean FIXED_ENTITY_IDS = true;
    private NettyTransport() {}

    public static <T> AttributeKey<T> key(String name) { return AttributeKey.valueOf(name); }

    static void initialize(Channel channel, ChannelHandler initializer, int limit) {
        channel.pipeline().addFirst("keel_flush", new FlushConsolidationHandler(32, true));
        channel.pipeline().addLast(initializer);
    }

    static boolean overLimit(ChannelOutboundBuffer out, int limit) {
        return out.totalPendingWriteBytes() > limit;
    }

    static void gather(ChannelOutboundBuffer out, ByteBuf batch, boolean classify, boolean terrain) throws Exception {
        out.forEachFlushedMessage(message -> {
            ByteBuf part = (ByteBuf) message;
            if (part.readableBytes() > batch.maxWritableBytes()
                    || (classify && QuicChannel.isTerrainRecord(part) != terrain)) return false;
            batch.writeBytes(part, part.readerIndex(), part.readableBytes());
            return true;
        });
    }

    static void writable(ChannelOutboundBuffer out, boolean value) {
        out.setUserDefinedWritability(1, value);
    }

    static void remove(ChannelOutboundBuffer out, int length) {
        out.removeBytes(length);
    }
}
