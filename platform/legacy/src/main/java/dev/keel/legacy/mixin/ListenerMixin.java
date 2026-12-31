package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyNetwork;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_3242", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.NetworkSystem", remap = false)
//?}
abstract class ListenerMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void keel$link(@Coerce Object server, CallbackInfo ci) {
        LegacyNetwork.linkListener(this, server);
    }

    @Redirect(method = {"func_151265_a", "method_14354"}, at = @At(value = "INVOKE",
            target = "Lio/netty/bootstrap/ServerBootstrap;bind()Lio/netty/channel/ChannelFuture;"))
    private ChannelFuture keel$bind(ServerBootstrap tcp) {
        return LegacyNetwork.bind(tcp, this);
    }
}
