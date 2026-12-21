package dev.keel.netty.benchmark;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.netty.FallbackConnector;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.chunk.ChunkStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.protobuf.ProtobufVarint32FrameDecoder;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Local offline 1.21.1 (protocol 767) client for the opt-in chunk loading benchmark. */
public final class ChunkLoadProbe extends SimpleChannelInboundHandler<ByteBuf> {
    private enum Phase { LOGIN, CONFIGURATION, PLAY }

    private static final int TARGET = 160;
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private final ArrayDeque<Long> outstanding = new ArrayDeque<>();
    private final List<Long> replies = new ArrayList<>();
    private final int port;
    private Phase phase = Phase.LOGIN;
    private int sent;
    private int chunks;
    private long start;
    private long elapsed;

    private ChunkLoadProbe(int port) {
        this.port = port;
    }

    public static void main(String[] args) throws Exception {
        if (!NativeLibrary.load(NativeLibrary.defaultCacheDir())) {
            throw new IllegalStateException(NativeLibrary.failure());
        }
        ChunkLoadProbe probe = new ChunkLoadProbe(Integer.parseInt(args[0]));
        NioEventLoopGroup group = new NioEventLoopGroup(1);
        try {
            Bootstrap bootstrap = new Bootstrap().group(group).channel(NioSocketChannel.class)
                    .handler(new ChannelInitializer<Channel>() {
                        @Override protected void initChannel(Channel channel) {
                            channel.pipeline().addLast("splitter", new ProtobufVarint32FrameDecoder());
                            ChunkCache.install(channel, false, "splitter");
                            channel.pipeline().addLast(probe);
                        }
                    });
            Channel channel = FallbackConnector.connect(bootstrap, InetAddress.getByName("127.0.0.1"),
                    probe.port, KeelConfig.DEFAULTS).sync().channel();
            try {
                System.out.println(probe.result.get(90, TimeUnit.SECONDS));
            } finally {
                channel.close().sync();
            }
        } finally {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
        }
    }

    @Override public void channelActive(ChannelHandlerContext ctx) {
        if (!(ctx.channel() instanceof QuicChannel) || ChunkCache.stats(ctx.channel()) == null) {
            result.completeExceptionally(new IllegalStateException("Expected QUIC with chunk cache"));
            return;
        }
        ByteBuf handshake = packet(ctx, 0).writeByte(255).writeByte(5);
        string(handshake, "127.0.0.1");
        send(ctx, handshake.writeShort(port).writeByte(2));
        ByteBuf login = packet(ctx, 0);
        string(login, "KeelProbe");
        send(ctx, login.writeLong(1).writeLong(2));
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf packet) {
        int id = packet.readUnsignedByte();
        if (phase == Phase.LOGIN) {
            if (id != 2) {
                throw new IllegalStateException("Expected offline login success");
            }
            send(ctx, packet(ctx, 3));
            ByteBuf settings = packet(ctx, 0);
            string(settings, "en_us");
            send(ctx, settings.writeByte(7).writeByte(0).writeBoolean(true).writeByte(127)
                    .writeByte(1).writeBoolean(false).writeBoolean(true));
            phase = Phase.CONFIGURATION;
        } else if (phase == Phase.CONFIGURATION) {
            if (id == 14) { // No known registry packs.
                send(ctx, packet(ctx, 7).writeByte(0));
            } else if (id == 3) {
                send(ctx, packet(ctx, 3));
                phase = Phase.PLAY;
            }
        } else {
            play(ctx, id, packet);
        }
    }

    private void play(ChannelHandlerContext ctx, int id, ByteBuf data) {
        switch (id) {
            case 64: // Player position, echo the teleport ID.
                send(ctx, packet(ctx, 0).writeBytes(data.skipBytes(33)));
                if (start == 0) {
                    start = System.nanoTime();
                    ping(ctx);
                }
                break;
            case 38: // Keep alive.
                send(ctx, packet(ctx, 24).writeLong(data.readLong()));
                break;
            case 12: // Batch finished. Request a fixed upper bound each tick.
                send(ctx, packet(ctx, 8).writeFloat(9));
                break;
            case 39: // Level chunk with light.
                if (++chunks == TARGET) {
                    elapsed = System.nanoTime() - start;
                    finish(ctx);
                }
                break;
            case 54: // Pong response.
                long timestamp = data.readLong();
                if (outstanding.isEmpty() || outstanding.removeFirst() != timestamp) {
                    throw new IllegalStateException("Unexpected pong");
                }
                replies.add(System.nanoTime() - timestamp);
                finish(ctx);
                break;
            default:
                break;
        }
    }

    private void ping(ChannelHandlerContext ctx) {
        if (elapsed == 0 && ctx.channel().isActive()) {
            sent++;
            long timestamp = System.nanoTime();
            outstanding.addLast(timestamp);
            send(ctx, packet(ctx, 33).writeLong(timestamp));
            ctx.executor().schedule(() -> ping(ctx), 100, TimeUnit.MILLISECONDS);
        }
    }

    // Drain every outstanding ping so a delayed reply cannot disappear from the tail.
    private void finish(ChannelHandlerContext ctx) {
        if (elapsed == 0 || replies.size() != sent || result.isDone()) {
            return;
        }
        ChunkStats stats = ChunkCache.stats(ctx.channel());
        if (start == 0 || sent == 0 || stats.packets() != chunks) {
            throw new IllegalStateException("Incomplete chunk workload");
        }
        Collections.sort(replies);
        result.complete("target=" + TARGET + " load_ms=" + TimeUnit.NANOSECONDS.toMillis(elapsed)
                + " pings=" + sent + " p50_ms=" + percentile(0.50) + " p95_ms=" + percentile(0.95)
                + " max_ms=" + percentile(1.0) + " decoded=" + chunks);
    }

    private long percentile(double fraction) {
        return TimeUnit.NANOSECONDS.toMillis(replies.get((int) Math.ceil(sent * fraction) - 1));
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) {
        result.completeExceptionally(new IllegalStateException("Disconnected after " + chunks + " chunks"));
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        result.completeExceptionally(cause);
        ctx.close();
    }

    private static void string(ByteBuf buffer, String ascii) {
        buffer.writeByte(ascii.length()).writeCharSequence(ascii, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static ByteBuf packet(ChannelHandlerContext ctx, int id) {
        return ctx.alloc().buffer(64, 128).writeByte(0).writeByte(id);
    }

    private static void send(ChannelHandlerContext ctx, ByteBuf buffer) {
        // All outbound probe packets fit in a single-byte VarInt length.
        ctx.writeAndFlush(buffer.setByte(0, buffer.readableBytes() - 1));
    }
}
