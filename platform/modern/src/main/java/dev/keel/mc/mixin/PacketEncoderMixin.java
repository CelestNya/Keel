package dev.keel.mc.mixin;

import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.ChunkLogin;
import dev.keel.mc.metrics.PacketNames;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.TcpLogin;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PlayCompression;
import dev.keel.netty.play.PayloadCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Measure original packet bytes before applying negotiated packet transforms. */
@Mixin(PacketEncoder.class)
abstract class PacketEncoderMixin {
    @Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V",
            at = @At("TAIL"))
    private void keel$encoded(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics == null) {
            return;
        }
        String name = PacketNames.of(packet);
        metrics.packetSent(name, out, out.readerIndex(), out.readableBytes());
        if (!metrics.server()) {
            if (packet instanceof ServerboundHelloPacket) {
                TcpLogin.listen(ctx.channel(), KeelMod.config());
                //? if <1.20.2 && !fabric {
                /*// FML 47 queues auto-read changes during activation. A pending clearReadPending
                // can remove read interest even when auto-read is already back on. Re-arm it
                // after the login transition, respecting deliberate pauses and QUIC flow control.
                var channel = ctx.channel();
                if (!(channel instanceof dev.keel.netty.QuicChannel)) {
                    ctx.executor().execute(() -> {
                        if (channel.isActive() && channel.config().isAutoRead()) channel.read();
                    });
                }
                *///?}
            }
            ChunkLogin.observe(ctx.channel(), packet);
            return;
        }
        if (!metrics.optimized()) return;
        if ("custom_payload".equals(name)) {
            PayloadCache cache = PayloadCache.of(ctx.channel());
            if (cache != null && cache.encode(out, KeelMod.config().publicChannels())) return;
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) {
            //? if >=26.4 {
            /*var light = chunk.lightData();
            ChunkCache.encode(ctx.channel(), out, light.skyUpdates().size(), light.blockUpdates().size(), ChunkCache.Format.BLOCK_BIOMES);
            *///?} else if >=26.3 {
            /*var light = chunk.lightData();
            ChunkCache.encode(ctx.channel(), out, light.skyUpdates().size(), light.blockUpdates().size(), ChunkCache.Format.COMPACT);
            *///?} else if >=26.2 {
            /*var light = chunk.getLightData();
            ChunkCache.encode(ctx.channel(), out, light.getSkyUpdates().size(), light.getBlockUpdates().size(), ChunkCache.Format.COMPACT);
            *///?} else if <1.20.2 {
            /*var light = chunk.getLightData();
            ChunkCache.encode(ctx.channel(), out, light.getSkyUpdates().size(), light.getBlockUpdates().size(), ChunkCache.Format.NAMED_NBT);
            *///?} else {
            var light = chunk.getLightData();
            ChunkCache.encode(ctx.channel(), out, light.getSkyUpdates().size(), light.getBlockUpdates().size(), ChunkCache.Format.NBT);
            //?}
        }
        PlayCompression.encode(ctx.channel(), name, out);
    }
}
