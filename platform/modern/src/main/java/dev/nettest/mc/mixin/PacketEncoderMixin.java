package dev.nettest.mc.mixin;

import dev.nettest.mc.metrics.PacketNames;
import dev.nettest.netty.ConnectionMetrics;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Counts (and optionally records) every serialized packet before vanilla compression. */
@Mixin(PacketEncoder.class)
abstract class PacketEncoderMixin {
    @Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V",
            at = @At("TAIL"))
    private void nettest$count(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics != null) {
            metrics.packetSent(PacketNames.of(packet), out, out.readerIndex(), out.readableBytes());
        }
    }
}
