package dev.keel.legacy;

import dev.keel.core.log.KeelLog;
import dev.keel.netty.KeelSession;
import dev.keel.netty.QuicChannel;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.net.InetSocketAddress;

/** Count the TCP stream at the pipeline head. QUIC already counts the compressed stream. */
public final class StreamTotals extends ChannelDuplexHandler {
    private long sent;
    private long received;

    public static void install(ChannelHandlerContext ctx) {
        Channel channel = ctx.channel();
        if (channel instanceof QuicChannel) {
            QuicChannel quic = (QuicChannel) channel;
            channel.closeFuture().addListener(done -> report("QUIC", quic.wireBytesSent(), quic.wireBytesReceived()));
        } else if (channel.remoteAddress() instanceof InetSocketAddress) {
            ctx.pipeline().addFirst("keel_totals", new StreamTotals());
        }
    }

    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof ByteBuf) received += ((ByteBuf) msg).readableBytes();
        ctx.fireChannelRead(msg);
    }

    @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (msg instanceof ByteBuf) sent += ((ByteBuf) msg).readableBytes();
        ctx.write(msg, promise);
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) {
        report(KeelSession.active(ctx.channel()) ? "Keel TCP" : "Vanilla TCP", sent, received);
        ctx.fireChannelInactive();
    }

    private static void report(String transport, long sent, long received) {
        // Skip short status pings. No packet samples or per-player history are retained.
        if (sent + received >= 16384) {
            KeelLog.info(transport + " stream bytes: sent=" + sent + ", received=" + received);
        }
    }
}
