package dev.keel.legacy;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.QuicServer;
import dev.keel.legacy.launchwrapper.NetworkTransformer;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.ServerTraffic;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPromise;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the production transformer against the two handler insertions used by LaunchWrapper. */
@Timeout(15)
public class LoginTest {
    public static class Handler extends ChannelInboundHandlerAdapter {
        public Handler(Cipher cipher) {}
    }

    public static class Remote {
        public final List<Object> managers = new ArrayList<>();
        public Object entry;

        public void initChannel(Channel channel) {
            managers.add(entry);
        }
    }

    public static class Manager extends ChannelInboundHandlerAdapter {
        public boolean reject;

        @Override public void channelActive(ChannelHandlerContext ctx) {
            if (reject) throw new IllegalStateException("Failed to initialize");
            channel = ctx.channel();
        }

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
            manager = transform(Manager.class, "net.minecraft.network.NetworkManager");
        }

        Class<?> transform(Class<?> type, String mapped) throws Exception {
            String name = type.getName();
            try (InputStream input = getResourceAsStream(name.replace('.', '/') + ".class")) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = input.read(buf)) >= 0;) bytes.write(buf, 0, n);
                byte[] result = new NetworkTransformer().transform(name, mapped, bytes.toByteArray());
                return defineClass(name, result, 0, result.length);
            }
        }

        void login(Channel channel) throws Exception {
            Object instance = manager.getConstructor().newInstance();
            manager.getField("channel").set(instance, channel);
            manager.getMethod("func_150727_a", SecretKey.class).invoke(instance, new SecretKeySpec(new byte[16], "AES"));
            assertTrue(manager.getField("encrypted").getBoolean(instance));
        }
    }

    public static class Listener {
        public Listener(Object server) {}
    }

    @Test void commandAndNetworkListenerShareOneServersCounters() throws Exception {
        Class<?> type = new Fixture().transform(Listener.class, "net.minecraft.network.NetworkSystem");
        Object first = new Object(), next = new Object();
        Object listener = type.getConstructor(Object.class).newInstance(first);
        assertSame(LegacyNetwork.metrics(first), LegacyNetwork.metrics(listener));
        assertNotSame(LegacyNetwork.metrics(next), LegacyNetwork.metrics(listener));
    }

    public static class Players {
        public void func_72374_b() {}
    }

    @Test void playerListSnapshotsAreLocalToOneServer() throws Exception {
        for (String name : new String[]{"ServerConfigurationManager", "PlayerList"}) {
            Class<?> type = new Fixture().transform(Players.class, "net.minecraft.server.management." + name);
            ServerTraffic.Source first = (ServerTraffic.Source) type.getConstructor().newInstance();
            ServerTraffic.Source next = (ServerTraffic.Source) type.getConstructor().newInstance();
            assertNull(first.keel$hostTraffic());
            type.getMethod("func_72374_b").invoke(first);
            assertEquals(0, first.keel$hostTraffic().online);
            assertNull(next.keel$hostTraffic());
            type.getMethod("func_72374_b").invoke(next);
            assertNotSame(first.keel$hostTraffic(), next.keel$hostTraffic());
        }
    }

    @Test void tickBetweenInitializerAndChannelActiveCannotDiscardANewConnection() throws Exception {
        for (boolean reject : new boolean[]{true, false}) {
            Fixture fixture = new Fixture();
            Class<?> remote = fixture.transform(Remote.class, "net.minecraft.network.NetworkSystem$1");
            Object initializer = remote.getConstructor().newInstance();
            ChannelInboundHandlerAdapter entry = (ChannelInboundHandlerAdapter) fixture.manager.getConstructor().newInstance();
            fixture.manager.getField("reject").set(entry, reject);
            remote.getField("entry").set(initializer, entry);
            List<?> managers = (List<?>) remote.getField("managers").get(initializer);
            EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
            try {
                remote.getMethod("initChannel", Channel.class).invoke(initializer, channel);
                if (!dev.keel.netty.NettyTransport.FIXED_ENTITY_IDS) {
                    assertSame(entry, managers.get(0), "1.12 keeps its own registration");
                    continue;
                }
                assertTrue(managers.isEmpty(), "a tick here must not see the unbound manager");
                channel.pipeline().addLast("packet_handler", entry);
                ChannelHandlerContext ctx = channel.pipeline().context("packet_handler");
                if (reject) {
                    assertThrows(IllegalStateException.class, () -> entry.channelActive(ctx));
                    assertTrue(managers.isEmpty());
                } else {
                    entry.channelActive(ctx);
                    assertSame(channel, fixture.manager.getField("channel").get(entry));
                    assertSame(entry, managers.get(0));
                    entry.channelActive(ctx);
                    assertEquals(1, managers.size());
                }
            } finally {
                channel.finish();
            }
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
                // Register before dispatch so a fast loopback reply cannot overtake the cipher switch.
                ChannelPromise login = channel.newPromise();
                login.addListener(done -> {
                    if (!done.isSuccess()) {
                        received.completeExceptionally(done.cause());
                        return;
                    }
                    try {
                        fixture.login(channel);
                    } catch (Exception | AssertionError error) {
                        received.completeExceptionally(error);
                    }
                });
                channel.writeAndFlush(Unpooled.buffer().writeByte(42), login);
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
