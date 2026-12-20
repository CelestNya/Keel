package dev.nettest.mc.mixin;

import dev.nettest.mc.metrics.PacketNames;
import dev.nettest.netty.ConnectionMetrics;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Counts (and optionally records) every decoded packet after vanilla decompression. */
@Mixin(PacketDecoder.class)
abstract class PacketDecoderMixin {
    /** Decoders are confined to their channel's event loop. */
    @Unique
    private int nettest$start;

    @Inject(method = "decode", at = @At("HEAD"))
    private void nettest$mark(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        nettest$start = in.readerIndex();
    }

    @Inject(method = "decode", at = @At("TAIL"))
    private void nettest$count(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics != null && !out.isEmpty() && out.get(out.size() - 1) instanceof Packet) {
            Packet<?> packet = (Packet<?>) out.get(out.size() - 1);
            metrics.packetReceived(PacketNames.of(packet), in, nettest$start, in.readerIndex() - nettest$start);
        }
    }
}
