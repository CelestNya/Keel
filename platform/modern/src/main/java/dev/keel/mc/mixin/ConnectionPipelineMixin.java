package dev.keel.mc.mixin;

import dev.keel.mc.KeelMod;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.TrafficFeed;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PlayCompression;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Installs per-connection handlers after vanilla has configured the pipeline. */
@Mixin(Connection.class)
abstract class ConnectionPipelineMixin {
    @Shadow
    public abstract boolean isMemoryConnection();

    @Shadow
    public abstract PacketFlow getReceiving();

    @Inject(method = "channelActive", at = @At("TAIL"))
    private void keel$install(ChannelHandlerContext ctx, CallbackInfo ci) {
        if (!isMemoryConnection()) {
            boolean server = getReceiving() == PacketFlow.SERVERBOUND;
            ConnectionMetrics metrics = ConnectionMetrics.install(ctx.channel(), server, KeelMod.config().serverTrafficSupported());
            //? if configuration {
            metrics.enableVanillaTickBatches();
            //?}
            //? if <1.18 {
            /*ChunkCache.format(ctx.channel(), ChunkCache.Format.BITSET_SECTIONS);
            *///?}
            ChunkCache.install(ctx.channel(), server, "splitter");
            PlayCompression.install(ctx.channel(), server, "splitter");
            TrafficFeed.install(ctx.channel(), server);
        }
    }
}
