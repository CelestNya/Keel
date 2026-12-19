package dev.nettest.mc.mixin;

import dev.nettest.core.nativeio.QuicServer;
import dev.nettest.core.server.QuicListeners;
import dev.nettest.mc.NetTestMod;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetAddress;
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

    @Inject(method = "startTcpServerListener", at = @At("TAIL"))
    private void nettest$bindQuic(InetAddress address, int port, CallbackInfo ci) {
        QuicServer server = QuicListeners.open(NetTestMod.config(), address, port);
        if (server != null) {
            synchronized (nettest$quicServers) {
                nettest$quicServers.add(server);
            }
        }
    }

    @Inject(method = "stop", at = @At("TAIL"))
    private void nettest$closeQuic(CallbackInfo ci) {
        synchronized (nettest$quicServers) {
            nettest$quicServers.forEach(QuicServer::close);
            nettest$quicServers.clear();
        }
    }
}
