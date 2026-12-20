package dev.keel.mc.mixin;

import dev.keel.mc.metrics.PacketNames;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.chunk.ChunkCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Measure original packet bytes before applying the negotiated chunk transform. */
@Mixin(PacketEncoder.class)
abstract class PacketEncoderMixin {
    @Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V",
            at = @At("TAIL"))
    private void keel$encoded(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics != null) {
            metrics.packetSent(PacketNames.of(packet), out, out.readerIndex(), out.readableBytes());
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket) {
            ChunkCache.encode(ctx.channel(), out);
        }
    }
}
