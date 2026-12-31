package dev.keel.netty;

import dev.keel.core.config.KeelConfig;
import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.core.nativeio.QuicServer;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PlayCompression;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class Netty40Test {
    private final InetAddress host = InetAddress.getLoopbackAddress();
    private final NioEventLoopGroup loops = new NioEventLoopGroup(2);
    private final KeelConfig config = KeelConfig.DEFAULTS;
    private final AtomicInteger initialized = new AtomicInteger();

    @BeforeAll static void load() {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
    }

    @AfterEach void stop() {
        loops.shutdownGracefully(0, 3, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private Channel connect(int port) throws Exception {
        return connect(port, config);
    }

    private Channel connect(int port, KeelConfig settings) throws Exception {
        ChannelInitializer<Channel> init = new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel channel) { initialized.incrementAndGet(); }
        };
        Bootstrap tcp = new Bootstrap().group(loops).channel(NioSocketChannel.class).handler(init);
        return FallbackConnector.connect(tcp, host, port, settings, init).sync().channel();
    }

    private static EmbeddedChannel protocol5(boolean server) {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        channel.pipeline().addFirst("splitter", new ChannelInboundHandlerAdapter());
        KeelSession.activate(channel, NativeSession.CAPABILITY_PLAY | NativeSession.CAPABILITY_CHUNK_CACHE
                | NativeSession.CAPABILITY_CHUNK_RETENTION | NativeSession.CAPABILITY_PAYLOAD_INDEX);
        ChunkCache.format(channel, ChunkCache.Format.ANVIL);
        ChunkCache.install(channel, server, "splitter");
        PlayCompression.install(channel, server, "splitter");
        return channel;
    }

    @Test void realNetty40PipelinePreservesInterleavedEntityAndBulkRecords() {
        EmbeddedChannel server = protocol5(true), client = protocol5(false);
        try {
            for (int i = 0; i < 8; i++) {
                boolean bulk = (i & 1) == 0;
                ByteBuf packet = Unpooled.buffer();
                if (bulk) packet.writeByte(38).writeShort(1).writeInt(4300).writeBoolean(true)
                        .writeZero(4300).writeInt(-8).writeInt(64).writeInt(65536);
                else packet.writeByte(21).writeInt(0x11223344).writeByte(-128).writeByte(i).writeByte(127);
                byte[] expected = new byte[packet.readableBytes()];
                packet.getBytes(0, expected);
                if (bulk) ChunkCache.encode(server, packet, 0, 0, ChunkCache.Format.BULK);
                PlayCompression.encode(server, bulk ? "bulk_chunk" : "move_entity_pos", packet);
                if (bulk && i > 0) assertTrue(packet.readableBytes() < 64);
                assertTrue(client.writeInbound(packet));
                ByteBuf actual = (ByteBuf) client.readInbound();
                try {
                    byte[] bytes = new byte[actual.readableBytes()];
                    actual.readBytes(bytes);
                    assertArrayEquals(expected, bytes);
                } finally { actual.release(); }
            }
            assertEquals(4, ChunkCache.stats(client).packets());
            assertTrue(ChunkCache.stats(client).hits() > 0);
        } finally {
            server.finish();
            client.finish();
        }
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
                assertTrue(KeelSession.supports(channel, NativeSession.CAPABILITY_PLAY | NativeSession.CAPABILITY_CHUNK_CACHE));
                assertTrue(KeelSession.supports(channel, NativeSession.CAPABILITY_SERVER_TRAFFIC));
                assertTrue(NettyTransport.FIXED_ENTITY_IDS);
                assertEquals(1, initialized.get());
                channel.write(Unpooled.wrappedBuffer(data, 0, 4096));
                channel.writeAndFlush(channel.alloc().directBuffer().writeBytes(data, 4096, data.length - 4096)).sync();
                assertArrayEquals(data, received.get(5, TimeUnit.SECONDS));
            } finally {
                channel.close().sync();
            }
        }
    }

    @Test void silentUdpSelectsTheRealTcpSocketOnce(@TempDir Path directory) throws Exception {
        try (ServerSocket tcp = new ServerSocket(0, 1, host);
             DatagramSocket udp = new DatagramSocket(0, host)) {
            // An ephemeral TCP port may already be in use by an unrelated UDP socket.
            Path file = directory.resolve("keel.properties");
            Files.write(file, Collections.singletonList("quic.port=" + udp.getLocalPort()));
            tcp.setSoTimeout(3000);
            Channel channel = connect(tcp.getLocalPort(), KeelConfig.load(file));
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
