package dev.keel.mc.mixin;

import dev.keel.mc.metrics.PacketNames;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PayloadCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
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
    private int keel$start;

    @Inject(method = "decode", at = @At("HEAD"))
    private void keel$mark(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        keel$start = in.readerIndex();
    }

    @Inject(method = "decode", at = @At("TAIL"))
    private void keel$count(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics != null && !out.isEmpty() && out.get(out.size() - 1) instanceof Packet) {
            Packet<?> packet = (Packet<?>) out.get(out.size() - 1);
            //? if <1.18 {
            /*if (packet instanceof ClientboundLoginPacket login) {
                dev.keel.mc.chunk.ChunkLogin.start(ctx.channel());
                ChunkCache.dimension(ctx.channel(), login.getDimension().location().toString());
            } else if (packet instanceof ClientboundRespawnPacket respawn) {
                ChunkCache.dimension(ctx.channel(), respawn.getDimension().location().toString());
            }
            *///?} else if !configuration {
            /*if (packet instanceof ClientboundLoginPacket login) {
                dev.keel.mc.chunk.ChunkLogin.start(ctx.channel());
                ChunkCache.dimension(ctx.channel(), login.dimension().location().toString());
            } else if (packet instanceof ClientboundRespawnPacket respawn) {
                ChunkCache.dimension(ctx.channel(), respawn.getDimension().location().toString());
            }
            *///?} else {
            var spawn = packet instanceof ClientboundLoginPacket login ? login.commonPlayerSpawnInfo()
                    : packet instanceof ClientboundRespawnPacket respawn ? respawn.commonPlayerSpawnInfo() : null;
            if (spawn != null) {
                //? if identifier {
                /*ChunkCache.dimension(ctx.channel(), spawn.dimension().identifier().toString());
                *///?} else {
                ChunkCache.dimension(ctx.channel(), spawn.dimension().location().toString());
                //?}
            }
            //?}
            String name = PacketNames.of(packet);
            int length = in.readerIndex() - keel$start;
            metrics.packetReceived(name, in, keel$start, length);
            if (!metrics.server() && "custom_payload".equals(name)) {
                PayloadCache cache = PayloadCache.of(ctx.channel());
                if (cache != null) cache.remember(ctx.channel(), in, keel$start, length);
            }
        }
    }
}
