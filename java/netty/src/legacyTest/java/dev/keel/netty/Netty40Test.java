package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicServer;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class Netty40Test {
    private final InetAddress host = InetAddress.getLoopbackAddress();
    private final NioEventLoopGroup loops = new NioEventLoopGroup(2);
    private final KeelConfig config = KeelConfig.DEFAULTS.streamOnly();
    private final AtomicInteger initialized = new AtomicInteger();

    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    @AfterEach void stop() {
        loops.shutdownGracefully(0, 3, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private Channel connect(int port) throws Exception {
        ChannelInitializer<Channel> init = new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel channel) { initialized.incrementAndGet(); }
        };
        Bootstrap tcp = new Bootstrap().group(loops).channel(NioSocketChannel.class).handler(init);
        return FallbackConnector.connect(tcp, host, port, config, init).sync().channel();
    }

    @Test void deliversHeapAndDirectBuffersInOrder() throws Exception {
        byte[] data = new byte[512 * 1024];
        new Random(7).nextBytes(data);
        CompletableFuture<byte[]> received = new CompletableFuture<>();
        ChannelInitializer<Channel> init = new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel channel) {
                channel.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf buf) throws Exception {
                        buf.readBytes(bytes, buf.readableBytes());
                        if (bytes.size() >= data.length) received.complete(bytes.toByteArray());
                    }
                });
            }
        };
        try (QuicServer server = QuicServer.bind(host, 0, "bbr", QuicChannel.acceptor(loops,
                new InetSocketAddress(host, 0), init, config))) {
            Channel channel = connect(server.port());
            try {
                assertTrue(channel instanceof QuicChannel);
                assertTrue(KeelSession.active(channel));
                assertEquals(1, initialized.get());
                channel.write(Unpooled.wrappedBuffer(data, 0, 4096));
                channel.writeAndFlush(channel.alloc().directBuffer().writeBytes(data, 4096, data.length - 4096)).sync();
                assertArrayEquals(data, received.get(5, TimeUnit.SECONDS));
            } finally {
                channel.close().sync();
            }
        }
    }

    @Test void silentUdpSelectsTheRealTcpSocketOnce() throws Exception {
        try (ServerSocket tcp = new ServerSocket(0, 1, host);
             DatagramSocket udp = new DatagramSocket(tcp.getLocalPort(), host)) {
            tcp.setSoTimeout(3000);
            Channel channel = connect(udp.getLocalPort());
            try (Socket peer = tcp.accept()) {
                assertTrue(channel instanceof NioSocketChannel);
                assertEquals(1, initialized.get());
                channel.writeAndFlush(Unpooled.buffer().writeByte(42)).sync();
                peer.setSoTimeout(3000);
                assertEquals(42, peer.getInputStream().read());
            } finally {
                channel.close().sync();
            }
        }
    }
}
