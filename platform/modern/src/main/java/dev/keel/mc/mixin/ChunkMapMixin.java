package dev.keel.mc.mixin;

import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.TrackedSender;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.KeelSession;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Start a sample when the tracking view asks for a position, before the readiness lookup. */
@Mixin(ChunkMap.class)
abstract class ChunkMapMixin {
    @Inject(method = "markChunkPendingToSend(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("HEAD"))
    private void keel$requested(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        if (!KeelMod.config().prioritizeChunks()) return;
        var connection = ((ServerListenerAccessor) player.connection).keel$connection();
        var channel = ((ConnectionAccessor) connection).keel$channel();
        if (!KeelSession.active(channel)) return;
        var metrics = ConnectionMetrics.of(channel);
        if (metrics == null) return;
        var feedback = metrics.trackBatches();
        ((TrackedSender) player.connection.chunkSender).keel$track(feedback);
        //? if recordpos {
        /*feedback.requested(pos.pack(), System.nanoTime());
        *///?} else {
        feedback.requested(pos.toLong(), System.nanoTime());
        //?}
    }
}
