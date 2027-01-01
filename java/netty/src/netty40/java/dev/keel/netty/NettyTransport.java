package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.AttributeKey;

import java.io.IOException;

/** Minecraft 1.7.10: 4.0.10 has neither flushed-message iteration nor user writability bits. */
public final class NettyTransport extends ChannelOutboundHandlerAdapter {
    static final boolean CAN_GATHER = false;
    public static final boolean FIXED_ENTITY_IDS = true;
    private final int limit;
    private int pending;

    private NettyTransport(int limit) { this.limit = limit; }

    public static <T> AttributeKey<T> key(String name) { return new AttributeKey<>(name); }

    static void initialize(Channel channel, ChannelHandler initializer, int limit) {
        channel.pipeline().addFirst("keel_flush", new NettyTransport(limit));
        channel.pipeline().addLast(initializer);
        // In 4.0 ChannelInitializer runs only on channelRegistered, even if added late.
        channel.pipeline().fireChannelRegistered();
    }

    @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        ByteBuf data = (ByteBuf) msg;
        int cost = Math.max(64, data.readableBytes());
        if (cost > limit - pending) {
            data.release();
            promise.tryFailure(new IOException("QUIC outbound queue full"));
            ctx.close();
            return;
        }
        pending += cost;
        // Void promises cannot carry a completion listener.
        ChannelPromise tracked = promise == ctx.voidPromise() ? ctx.newPromise() : promise;
        tracked.addListener(done -> pending -= cost);
        ctx.write(data, tracked);
    }

    static boolean overLimit(ChannelOutboundBuffer out, int limit) { return false; } // Checked on enqueue.

    static void gather(ChannelOutboundBuffer out, ByteBuf batch, boolean classify, boolean terrain) {
        ByteBuf part = (ByteBuf) out.current();
        batch.writeBytes(part, part.readerIndex(), part.readableBytes());
    }

    static void writable(ChannelOutboundBuffer out, boolean value) {
        // Netty still enforces its high/low water marks while QuicChannel pauses doWrite.
    }

    static void remove(ChannelOutboundBuffer out, int length) { out.remove(); }
}
