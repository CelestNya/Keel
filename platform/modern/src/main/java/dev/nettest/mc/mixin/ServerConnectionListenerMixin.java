package dev.nettest.mc.mixin;

import dev.nettest.core.nativeio.QuicServer;
import dev.nettest.core.server.QuicListeners;
import dev.nettest.mc.NetTestMod;
import dev.nettest.netty.QuicChannel;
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
abstract class ServerConnectionListenerMixin {
    @Unique
    private final List<QuicServer> nettest$quicServers = new ArrayList<>();

    @Redirect(method = "startTcpServerListener", at = @At(value = "INVOKE",
            target = "Lio/netty/bootstrap/ServerBootstrap;bind()Lio/netty/channel/ChannelFuture;", remap = false))
    private ChannelFuture nettest$bindQuic(ServerBootstrap tcp) {
        ChannelFuture bound = tcp.bind().syncUninterruptibly();
        InetSocketAddress local = (InetSocketAddress) bound.channel().localAddress();
        var config = NetTestMod.config();
        int port = config.quicPort() == 0 ? local.getPort() : config.quicPort();
        QuicServer server = QuicListeners.open(config, local.getAddress(), local.getPort(),
                QuicChannel.acceptor(tcp.config().childGroup(), new InetSocketAddress(local.getAddress(), port),
                        tcp.config().childHandler()));
        if (server != null) {
            synchronized (nettest$quicServers) {
                nettest$quicServers.add(server);
            }
        }
        return bound;
    }

    @Inject(method = "stop", at = @At("TAIL"))
    private void nettest$closeQuic(CallbackInfo ci) {
        synchronized (nettest$quicServers) {
            nettest$quicServers.forEach(QuicServer::close);
            nettest$quicServers.clear();
        }
    }
}
