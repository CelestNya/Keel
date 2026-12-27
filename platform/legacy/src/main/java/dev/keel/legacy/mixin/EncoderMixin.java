package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyPackets;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_2545", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.NettyPacketEncoder", remap = false)
//?}
abstract class EncoderMixin {
    @Inject(method = {
            "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/IPacket;Lio/netty/buffer/ByteBuf;)V",
            "method_10838(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/class_2596;Lio/netty/buffer/ByteBuf;)V"
    }, at = @At("TAIL"))
    private void keel$encoded(ChannelHandlerContext ctx, @Coerce Object packet, ByteBuf out, CallbackInfo ci) {
        LegacyPackets.encoded(ctx, packet, out);
    }
}
