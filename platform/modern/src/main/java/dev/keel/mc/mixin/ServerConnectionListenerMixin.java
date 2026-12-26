package dev.keel.mc.mixin;

import dev.keel.core.chunk.TerrainPool;
import dev.keel.core.nativeio.QuicServer;
import dev.keel.core.server.QuicListeners;
import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.TerrainSource;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.chunk.TerrainHistory;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelFuture;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Opens a QUIC endpoint on the same port as every TCP listener. This covers dedicated
 * servers and "Open to LAN", which both go through {@code startTcpServerListener}.
 */
@Mixin(ServerConnectionListener.class)
abstract class ServerConnectionListenerMixin implements TerrainSource {
    @Unique private final TerrainPool keel$terrainPool = new TerrainPool();

    @Override
    public TerrainPool keel$terrainPool() {
        return keel$terrainPool;
    }

    @Unique
    private final List<QuicServer> keel$quicServers = new ArrayList<>();

    @Override
    public String keel$udpPorts() {
        synchronized (keel$quicServers) {
            return keel$quicServers.stream().map(QuicServer::port).toList().toString();
        }
    }

    @Redirect(method = "startTcpServerListener", at = @At(value = "INVOKE",
            target = "Lio/netty/bootstrap/ServerBootstrap;bind()Lio/netty/channel/ChannelFuture;", remap = false))
    private ChannelFuture keel$bindQuic(ServerBootstrap tcp) {
        ChannelFuture bound = tcp.bind().syncUninterruptibly();
        InetSocketAddress local = (InetSocketAddress) bound.channel().localAddress();
        var config = KeelMod.config();
        if (config.tcpEnabled() && config.chunkDeltas()) new TerrainHistory().attach(bound.channel());
        int port = config.quicPort() == 0 ? local.getPort() : config.quicPort();
        QuicServer server = QuicListeners.open(config, local.getAddress(), local.getPort(),
                QuicChannel.acceptor(tcp.config().childGroup(), new InetSocketAddress(local.getAddress(), port),
                        tcp.config().childHandler(), config));
        if (server != null) {
            synchronized (keel$quicServers) {
                keel$quicServers.add(server);
            }
        }
        return bound;
    }

    @Inject(method = "stop", at = @At("TAIL"))
    private void keel$closeQuic(CallbackInfo ci) {
        synchronized (keel$quicServers) {
            keel$quicServers.forEach(QuicServer::close);
            keel$quicServers.clear();
        }
    }
}
