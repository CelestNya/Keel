package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.chunk.TerrainHistory;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

/** The supported protocols share login query and answer IDs. Only installed during TCP login. */
public final class TcpLogin extends SimpleChannelInboundHandler<ByteBuf> {
    private static final String NAME = "keel_tcp_login";
    private static final byte[] KEY = "keel:tcp".getBytes(StandardCharsets.US_ASCII);
    // Canonical three-byte VarInt, echoed verbatim by vanilla clients.
    private static final int TRANSACTION = 0xcba502;
    private final KeelConfig config;
    private final CompletableFuture<Void> waiting;
    private final long started = System.nanoTime();

    private TcpLogin(KeelConfig config, CompletableFuture<Void> waiting) {
        this.config = config;
        this.waiting = waiting;
    }

    public static boolean enabled(Channel channel, KeelConfig config) {
        return config.tcpEnabled() && NativeLibrary.isAvailable() && !(channel instanceof QuicChannel);
    }

    /** Arm only after a login hello, never during a status ping or play. */
    public static void listen(Channel channel, KeelConfig config) {
        if (enabled(channel, config) && channel.pipeline().get(NAME) == null) {
            channel.pipeline().addAfter("splitter", NAME, new TcpLogin(config, null));
        }
    }

    /** The server tick continues to enforce vanilla's login deadline while waiting. */
    public static CompletableFuture<Void> query(Channel channel, KeelConfig config) {
        CompletableFuture<Void> waiting = new CompletableFuture<>();
        channel.eventLoop().execute(() -> {
            if (!channel.isActive()) return;
            // Our query is already framed. A mod that installed vanilla compression
            // first expects a data-length field, so stay on the existing TCP stream.
            if (channel.pipeline().get("compress") != null || channel.pipeline().get("decompress") != null) {
                waiting.complete(null);
                return;
            }
            try {
                channel.pipeline().addAfter("splitter", NAME, new TcpLogin(config, waiting));
                ByteBuf query = channel.alloc().buffer(16);
                query.writeByte(7 + KEY.length).writeByte(4).writeMedium(TRANSACTION)
                        .writeByte(KEY.length).writeBytes(KEY).writeByte(config.compressionWindowLog())
                        .writeByte(config.maxPeerWindowLog());
                send(channel, query);
            } catch (RuntimeException error) {
                channel.pipeline().fireExceptionCaught(error);
                channel.close();
            }
        });
        return waiting;
    }

    private static void send(Channel channel, ByteBuf framed) {
        // Already length-prefixed, but still subject to the vanilla login cipher.
        channel.pipeline().context("prepender").writeAndFlush(framed).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf packet) throws Exception {
        int start = packet.readerIndex();
        int id = packet.isReadable() ? packet.getUnsignedByte(start) : -1;
        boolean server = waiting != null;
        if (id != (server ? 2 : 4) || packet.readableBytes() < 5
                || packet.getUnsignedMedium(start + 1) != TRANSACTION || (!server && !ourQuery(packet))) {
            if (!server && (id == 0 || id == 2 || id == 3)) ctx.pipeline().remove(this);
            ctx.fireChannelRead(packet.retain());
            return;
        }
        Channel channel = ctx.channel();
        ctx.pipeline().remove(this);
        if (server && packet.readableBytes() == 5 && packet.getByte(start + 4) == 0) {
            waiting.complete(null);
            return;
        }
        if (!server && (packet.getUnsignedByte(start + 5 + KEY.length) > config.maxPeerWindowLog()
                || packet.getUnsignedByte(start + 6 + KEY.length) < config.compressionWindowLog())) {
            send(channel, channel.alloc().buffer(6).writeByte(5).writeByte(2).writeMedium(TRANSACTION).writeByte(0));
            return;
        }
        NativeSession session = KeelSession.create(config, server, false);
        channel.closeFuture().addListener(ignored -> session.close());
        try {
            if (server) {
                ConnectionMetrics metrics = ConnectionMetrics.of(channel);
                if (metrics != null) metrics.tcpQueryNanos(System.nanoTime() - started);
                if (packet.getByte(start + 4) != 1 || packet.readableBytes() != 20) {
                    throw new CorruptedFrameException("Invalid Keel TCP answer");
                }
                packet.skipBytes(5);
                if (TcpStream.read(session, packet) != 0 || !session.peerAccepted()) {
                    throw new CorruptedFrameException("Expected a complete Keel hello");
                }
                TerrainHistory history = channel.parent() == null ? null : TerrainHistory.of(channel.parent());
                if (history != null) history.attach(channel);
            }
            int size = session.pendingWire();
            int prefix = server ? 0 : 6;
            ByteBuf hello = channel.alloc().directBuffer(prefix + size);
            try {
                if (!server) hello.writeByte(size + 5).writeByte(2).writeMedium(TRANSACTION).writeByte(1);
                session.drainWire(hello.nioBuffer(prefix, size), 0, size);
            } catch (Exception error) {
                hello.release();
                throw error;
            }
            send(channel, hello.writerIndex(prefix + size));
            TcpStream.install(channel, session, server);
            if (server) waiting.complete(null);
        } catch (Exception error) {
            channel.close();
            throw error;
        }
    }

    private static boolean ourQuery(ByteBuf packet) {
        int start = packet.readerIndex();
        if (packet.readableBytes() != 7 + KEY.length || packet.getByte(start + 4) != KEY.length) return false;
        for (int i = 0; i < KEY.length; i++) {
            if (packet.getByte(start + 5 + i) != KEY[i]) return false;
        }
        return true;
    }
}
