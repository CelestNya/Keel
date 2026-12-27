package dev.keel.legacy;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicServer;
import dev.keel.legacy.launchwrapper.NetworkTransformer;
import dev.keel.netty.QuicChannel;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the production transformer against the two handler insertions used by LaunchWrapper. */
@Timeout(15)
public class LoginTest {
    public static class Handler extends ChannelInboundHandlerAdapter {
        public Handler(Cipher cipher) {}
    }

    public static class Manager {
        public Channel channel;
        public boolean encrypted;

        public void func_150727_a(SecretKey key) throws Exception {
            channel.pipeline().addBefore("splitter", "decrypt", new Handler(cipher(Cipher.DECRYPT_MODE, key)));
            channel.pipeline().addBefore("prepender", "encrypt", new Handler(cipher(Cipher.ENCRYPT_MODE, key)));
            encrypted = true;
        }
    }

    public static Cipher cipher(int mode, SecretKey key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
        cipher.init(mode, key, new IvParameterSpec(key.getEncoded()));
        return cipher;
    }

    private static class Fixture extends ClassLoader {
        private final Class<?> manager;

        Fixture() throws Exception {
            super(LoginTest.class.getClassLoader());
            String name = Manager.class.getName();
            try (InputStream input = getResourceAsStream(name.replace('.', '/') + ".class")) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = input.read(buf)) >= 0;) bytes.write(buf, 0, n);
                byte[] result = new NetworkTransformer().transform(name, "net.minecraft.network.NetworkManager", bytes.toByteArray());
                manager = defineClass(name, result, 0, result.length);
            }
        }

        void login(Channel channel) throws Exception {
            Object instance = manager.getConstructor().newInstance();
            manager.getField("channel").set(instance, channel);
            manager.getMethod("func_150727_a", SecretKey.class).invoke(instance, new SecretKeySpec(new byte[16], "AES"));
            assertTrue(manager.getField("encrypted").getBoolean(instance));
        }
    }

    @Test void ordinaryPipelineKeepsBothMinecraftHandlers() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            channel.pipeline().addLast("splitter", new ChannelInboundHandlerAdapter());
            channel.pipeline().addLast("prepender", new ChannelInboundHandlerAdapter());
            new Fixture().login(channel);
            assertInstanceOf(Handler.class, channel.pipeline().get("decrypt"));
            assertInstanceOf(Handler.class, channel.pipeline().get("encrypt"));
        } finally {
            channel.finish();
        }
    }

    @Test void quicCompressesAfterTheLoginWriteCompletes(@TempDir Path game) throws Exception {
        // The loaded DLL stays mapped until JVM exit on Windows.
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
        LegacyNetwork.initialize(game);
        Fixture fixture = new Fixture();
        InetAddress host = InetAddress.getLoopbackAddress();
        NioEventLoopGroup loops = new NioEventLoopGroup(2);
        CompletableFuture<byte[]> received = new CompletableFuture<>();
        byte[] payload = new byte[128 * 1024];
        java.util.Arrays.fill(payload, (byte) 73);
        ChannelInitializer<Channel> server = new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel channel) {
                channel.pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
                    @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf data) throws Exception {
                        assertEquals(42, data.readByte());
                        fixture.login(channel);
                        ctx.writeAndFlush(Unpooled.wrappedBuffer(payload));
                    }
                });
            }
        };
        try (QuicServer listener = QuicServer.bind(host, 0, "bbr", QuicChannel.acceptor(loops,
                new InetSocketAddress(host, 0), server, LegacyNetwork.settings()))) {
            Bootstrap tcp = new Bootstrap().group(loops).channel(NioSocketChannel.class).handler(
                    new SimpleChannelInboundHandler<ByteBuf>() {
                        @Override protected void channelRead0(ChannelHandlerContext ctx, ByteBuf data) {
                            byte[] bytes = new byte[data.readableBytes()];
                            data.readBytes(bytes);
                            received.complete(bytes);
                        }
                    });
            Channel channel = LegacyNetwork.connect(tcp, host, listener.port()).sync().channel();
            try {
                channel.writeAndFlush(Unpooled.buffer().writeByte(42)).addListener(done -> fixture.login(channel));
                assertArrayEquals(payload, received.get(5, TimeUnit.SECONDS));
                assertTrue(((QuicChannel) channel).wireBytesReceived() < 1024);
            } finally {
                channel.close().sync();
            }
        } finally {
            loops.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
        }
    }
}
