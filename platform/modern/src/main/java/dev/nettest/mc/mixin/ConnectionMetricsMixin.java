package dev.nettest.mc.mixin;

import dev.nettest.netty.ConnectionMetrics;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Measures every remote connection, over QUIC or TCP. */
@Mixin(Connection.class)
abstract class ConnectionMetricsMixin {
    @Shadow
    public abstract boolean isMemoryConnection();

    @Shadow
    public abstract PacketFlow getReceiving();

    @Inject(method = "channelActive", at = @At("TAIL"))
    private void nettest$measure(ChannelHandlerContext ctx, CallbackInfo ci) {
        if (!isMemoryConnection()) {
            ConnectionMetrics.install(ctx.channel(), getReceiving() == PacketFlow.SERVERBOUND);
        }
    }
}
