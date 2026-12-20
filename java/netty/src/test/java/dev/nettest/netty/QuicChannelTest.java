package dev.nettest.netty;

import dev.nettest.core.config.NetTestConfig;
import dev.nettest.core.nativeio.NativeLibrary;
import dev.nettest.core.nativeio.QuicServer;
import dev.nettest.core.nativeio.QuicStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class QuicChannelTest {
    private final InetAddress host = InetAddress.getLoopbackAddress();
    private final NioEventLoopGroup loops = new NioEventLoopGroup(2);
    private final AtomicInteger initialized = new AtomicInteger();

    @BeforeAll
    static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()), () -> "load failed: " + NativeLibrary.failure());
    }

    @AfterEach
    void stop() {
        loops.shutdownGracefully(0, 3, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private ChannelFuture connect(int port, Consumer<Channel> init) {
        Bootstrap bootstrap = new Bootstrap().group(loops).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<Channel>() {
                    @Override protected void initChannel(Channel channel) {
                        initialized.incrementAndGet();
                        init.accept(channel);
                    }
                });
        return FallbackConnector.connect(bootstrap, host, port, NetTestConfig.DEFAULTS);
    }

    @Test
    void exchangesFragmentedDataAndResumesPausedReads() throws Exception {
        CompletableFuture<Channel> echoed = new CompletableFuture<>();
        byte[] sent = new byte[512 * 1024];
        new Random(731).nextBytes(sent);
        byte[] received = new byte[sent.length];
        CompletableFuture<Void> complete = new CompletableFuture<>();
        ChannelInitializer<Channel> echo = new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel channel) {
                channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        ctx.writeAndFlush(msg).addListener(done -> echoed.complete(channel));
                    }
                });
            }
        };
        try (QuicServer server = QuicServer.bind(host, 0, "cubic",
                QuicChannel.acceptor(loops, new InetSocketAddress(host, 0), echo))) {
            Channel client = connect(server.port(), ch -> {
                ch.config().setAutoRead(false);
                ch.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                    private int position;

                    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf data) {
                        int len = data.readableBytes();
                        data.readBytes(received, position, len);
                        position += len;
                        if (position == received.length) {
                            complete.complete(null);
                        }
                    }
                });
            }).sync().channel();
            try {
                assertInstanceOf(QuicChannel.class, client);
                assertEquals(1, initialized.get());
                client.write(Unpooled.wrappedBuffer(sent, 0, 7));
                client.writeAndFlush(client.alloc().directBuffer().writeBytes(sent, 7, sent.length - 7)).sync();
                Channel peer = echoed.get(5, TimeUnit.SECONDS);
                assertFalse(complete.isDone());
                client.config().setAutoRead(true);
                complete.get(5, TimeUnit.SECONDS);
                assertArrayEquals(sent, received);
                QuicChannel quic = (QuicChannel) client;
                assertTrue(quic.wireBytesSent() > sent.length, "hello and frame headers are counted");
                assertTrue(quic.wireBytesReceived() > sent.length);
                QuicStats stats = quic.quicStats();
                assertNotNull(stats);
                assertTrue(stats.udpBytesSent() > quic.wireBytesSent(), "UDP adds QUIC overhead");
                client.close().sync();
                assertNull(quic.quicStats());
                assertTrue(peer.closeFuture().await(5, TimeUnit.SECONDS));
            } finally {
                client.close().sync();
            }
        }
    }

    @Test
    void refusedStreamFallsBackWithoutSendingHelloOverTcp() throws Exception {
        try (ServerSocket tcp = new ServerSocket(0, 1, host);
             QuicServer refused = QuicServer.bind(host, tcp.getLocalPort(), "cubic", (c, h, p) -> null)) {
            verifyTcp(tcp, refused.port());
        }
    }

    @Test
    void silentUdpFallsBackToVanilla() throws Exception {
        try (ServerSocket tcp = new ServerSocket(0, 1, host);
             DatagramSocket silent = new DatagramSocket(tcp.getLocalPort(), host)) {
            verifyTcp(tcp, silent.getLocalPort());
        }
    }

    private void verifyTcp(ServerSocket tcp, int port) throws Exception {
        tcp.setSoTimeout(5000);
        Channel client = connect(port, ch -> {}).sync().channel();
        try (Socket peer = tcp.accept()) {
            peer.setSoTimeout(5000);
            assertInstanceOf(NioSocketChannel.class, client);
            assertEquals(1, initialized.get());
            client.writeAndFlush(Unpooled.wrappedBuffer(new byte[] {42})).sync();
            assertEquals(42, peer.getInputStream().read());
        } finally {
            client.close().sync();
        }
    }

    @Test
    void cancellationDoesNotStartTcp() throws Exception {
        try (DatagramSocket silent = new DatagramSocket(0, host)) {
            ChannelFuture attempt = connect(silent.getLocalPort(), ch -> {});
            assertTrue(attempt.cancel(false));
            assertTrue(attempt.channel().closeFuture().await(5, TimeUnit.SECONDS));
            assertEquals(0, initialized.get());
        }
    }
}
