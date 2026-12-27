package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyPackets;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_2543", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.NettyPacketDecoder", remap = false)
//?}
abstract class DecoderMixin {
    @Inject(method = "decode", at = @At("HEAD"))
    private void keel$mark(ChannelHandlerContext ctx, ByteBuf in, List<?> packets, CallbackInfo ci) {
        LegacyPackets.mark(ctx, in, packets);
    }

    @Inject(method = "decode", at = @At("TAIL"))
    private void keel$decoded(ChannelHandlerContext ctx, ByteBuf in, List<?> packets, CallbackInfo ci) {
        LegacyPackets.decoded(ctx, in, packets);
    }
}
