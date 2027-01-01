package dev.keel.netty;

import dev.keel.core.config.CongestionControl;
import dev.keel.core.config.KeelConfig;
import dev.keel.core.log.KeelLog;
import dev.keel.core.nativeio.NativeException;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.chunk.TerrainHistory;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.channels.ClosedChannelException;
import java.util.List;

/** Switch each direction after its last vanilla-framed hello. The original splitter
 * stays in place: the same socket read may already contain several more frames. */
final class ForgeStream extends SimpleChannelInboundHandler<ByteBuf> {
    private static final int HELLO = 0xfcffffff; // VarInt -4
    private final NativeSession session;
    private final boolean server;
    private final CongestionControl congestion;
    private boolean ready;

    private ForgeStream(NativeSession session, boolean server, CongestionControl congestion) {
        this.congestion = congestion;
        this.session = session;
        this.server = server;
    }

    static boolean compatible(Channel channel) {
        ChannelPipeline p = channel.pipeline();
        return p.get("splitter") != null && p.get("prepender") != null
                && p.get("encoder") != null && p.get("decoder") != null
                && (p.get("compress") == null) == (p.get("decompress") == null);
    }

    static void start(Channel channel, KeelConfig settings, boolean server, String after) {
        try {
            NativeSession session = KeelSession.create(settings, server, false,
                    channel instanceof TcpGameChannel ? TcpGameChannel.CAPABILITY : 0);
            channel.closeFuture().addListener(done -> session.close());
            // Forge TCP shares the listener's terrain history, like Keel TCP does in
            // TcpLogin. Without it chunkCache.delta never emits patches on this stream.
            if (server && channel.parent() != null && TerrainHistory.of(channel) == null) {
                TerrainHistory history = TerrainHistory.of(channel.parent());
                if (history != null) history.attach(channel);
            }
            ForgeStream stream = new ForgeStream(session, server, CongestionControl.fromName(settings.congestion()));
            channel.pipeline().addAfter(after, "keel_forge", stream);
            // The client's REGISTER answer is still inside the Minecraft encoder.
            if (!server) channel.eventLoop().execute(() -> {
                if (!channel.isActive()) return;
                try {
                    stream.sendHello(channel);
                } catch (Exception failure) {
                    channel.close();
                    channel.pipeline().fireExceptionCaught(failure);
                }
            });
        } catch (NativeException failure) {
            channel.close();
            channel.pipeline().fireExceptionCaught(failure);
        }
    }

    private void sendHello(Channel channel) throws NativeException {
        int n = session.pendingWire();
        ByteBuf hello = channel.alloc().directBuffer(5 + n);
        try {
            hello.writeInt(HELLO).writeByte(15);
            // Netty 4.0 may return a nonzero position. JNI addresses the buffer base.
            session.drainWire(hello.nioBuffer(5, n).slice(), 0, n);
            ChannelPipeline p = channel.pipeline();
            p.context("encoder").writeAndFlush(hello.writerIndex(5 + n)).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
            hello = null;
            if (p.get("compress") != null) p.remove("compress");
            p.addBefore("prepender", "keel_encode", new Encoder(session));
        } finally {
            if (hello != null) hello.release();
        }
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf in) throws Exception {
        try {
            if (!ready) {
                int start = in.readerIndex();
                if (in.readableBytes() < 5 || in.getInt(start) != HELLO || in.getByte(start + 4) != 15) {
                    ctx.fireChannelRead(in.retain());
                    return;
                }
                in.skipBytes(5);
                if (in.readableBytes() != (server ? 15 : 12) || read(in) != 0 || !session.peerAccepted()) {
                    throw new CorruptedFrameException("Invalid Forge stream hello");
                }
                if (server) sendHello(ctx.channel());
                if (ctx.pipeline().get("decompress") != null) ctx.pipeline().remove("decompress");
                ctx.pipeline().addAfter(ctx.name(), "keel_inner", new Packets());
                TcpCongestion.apply(ctx.channel(), congestion);
                KeelSession.activate(ctx.channel(), session.capabilities());
                KeelSession.installPacketHandlers(ctx.channel(), server, "keel_inner");
                if (KeelSession.supports(ctx.channel(), TcpGameChannel.CAPABILITY)) {
                    ((TcpGameChannel) ctx.channel()).negotiate("keel_inner");
                }
                ready = true;
                KeelLog.info("Keel TCP Zstd " + (server ? "accepted from " : "connected to ") + ctx.channel().remoteAddress());
                return;
            }
            long started = System.nanoTime();
            int size = read(in);
            if (size <= 0 || size > Encoder.BATCH) throw new CorruptedFrameException("Invalid Forge stream batch");
            ByteBuf plain = ctx.alloc().directBuffer(size);
            try {
                plain.writerIndex(session.drainApp(plain.nioBuffer(0, size), 0, size));
            } catch (Exception failure) {
                plain.release();
                throw failure;
            }
            ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
            if (metrics != null) metrics.decoded(System.nanoTime() - started);
            ctx.fireChannelRead(plain);
        } catch (Exception failure) {
            ctx.close();
            throw failure;
        }
    }

    private int read(ByteBuf in) throws NativeException {
        int n = in.readableBytes();
        if (in.isDirect() && in.nioBufferCount() == 1) return session.read(in.nioBuffer().slice(), 0, n);
        ByteBuf copy = in.alloc().directBuffer(n);
        try { return session.read(copy.writeBytes(in).nioBuffer(), 0, n); }
        finally { copy.release(); }
    }

    /** The decrypted inner stream still uses Minecraft's 21-bit packet lengths. */
    private static final class Packets extends ByteToMessageDecoder {
        @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            int size = 0;
            for (int i = 0; i < 3; i++) {
                if (in.readableBytes() <= i) return;
                int b = in.getUnsignedByte(in.readerIndex() + i);
                size |= (b & 127) << (7 * i);
                if (b >= 128) continue;
                if (size == 0) break;
                if (in.readableBytes() >= size + i + 1) {
                    in.skipBytes(i + 1);
                    // Netty 4.0 may compact the cumulation before dispatching its decoded messages.
                    out.add(in.readBytes(size));
                }
                return;
            }
            ctx.close();
            throw new CorruptedFrameException("Invalid inner packet length");
        }
    }

    /** Netty 4.0 has no CoalescingBufferQueue. Bound staging memory and drain on every flush. */
    private static final class Encoder extends ChannelOutboundHandlerAdapter {
        static final int BATCH = 256 << 10;
        private final NativeSession session;
        private ByteBuf batch;
        private ChannelPromise pending;

        Encoder(NativeSession session) { this.session = session; }

        @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (!(msg instanceof ByteBuf)) {
                drain(ctx);
                ctx.write(msg, promise);
                return;
            }
            ByteBuf in = (ByteBuf) msg;
            try {
                if (!in.isReadable()) {
                    promise.trySuccess();
                    return;
                }
                while (in.isReadable()) {
                    if (batch == null) {
                        batch = ctx.alloc().directBuffer(Math.min(BATCH, Math.max(1024, in.readableBytes())), BATCH);
                        pending = ctx.newPromise();
                        pending.addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
                    }
                    batch.writeBytes(in, Math.min(in.readableBytes(), batch.maxWritableBytes()));
                    if (!in.isReadable() && promise != ctx.voidPromise()) {
                        pending.addListener(done -> {
                            if (done.isSuccess()) promise.trySuccess();
                            else promise.tryFailure(done.cause());
                        });
                    }
                    if (batch.readableBytes() == BATCH) drain(ctx);
                }
            } finally {
                in.release();
            }
        }

        @Override public void flush(ChannelHandlerContext ctx) throws Exception {
            drain(ctx);
            ctx.flush();
        }

        private void drain(ChannelHandlerContext ctx) throws NativeException {
            if (batch == null) return;
            ByteBuf input = batch;
            ChannelPromise result = pending;
            batch = null;
            pending = null;
            ByteBuf wire = null;
            try {
                long started = System.nanoTime();
                int n = session.write(input.nioBuffer(), 0, input.readableBytes());
                wire = ctx.alloc().directBuffer(n + 3);
                VarInts.write(wire, n);
                int prefix = wire.writerIndex();
                session.drainWire(wire.nioBuffer(prefix, n).slice(), 0, n);
                ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
                if (metrics != null) metrics.encoded(System.nanoTime() - started);
                ctx.write(wire.writerIndex(prefix + n), result);
                wire = null;
            } catch (NativeException | RuntimeException failure) {
                result.tryFailure(failure);
                ctx.close();
                throw failure;
            } finally {
                input.release();
                if (wire != null) wire.release();
            }
        }

        @Override public void handlerRemoved(ChannelHandlerContext ctx) {
            if (batch != null) {
                batch.release();
                batch = null;
                pending.tryFailure(new ClosedChannelException());
            }
        }
    }
}
