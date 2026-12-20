package dev.nettest.mc.mixin;

import dev.nettest.mc.NetTestMod;
import dev.nettest.netty.FallbackConnector;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.net.InetAddress;

/** Reuse the fully configured vanilla bootstrap for TCP fallback and its initializer for QUIC. */
@Mixin(Connection.class)
abstract class ConnectionMixin {
    @Redirect(method = "connect", at = @At(value = "INVOKE",
            target = "Lio/netty/bootstrap/Bootstrap;connect(Ljava/net/InetAddress;I)Lio/netty/channel/ChannelFuture;",
            remap = false))
    private static ChannelFuture nettest$connect(Bootstrap tcp, InetAddress address, int port) {
        return FallbackConnector.connect(tcp, address, port, NetTestMod.config());
    }
}
