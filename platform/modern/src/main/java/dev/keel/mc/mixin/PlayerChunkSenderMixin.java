package dev.keel.mc.mixin;

import dev.keel.core.chunk.ChunkMotion;
import dev.keel.core.chunk.ChunkPriority;
import dev.keel.mc.KeelMod;
import dev.keel.netty.QuicChannel;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Comparator;

/** Rank only pending chunks. Leave batch boundaries, acknowledgements and quotas to vanilla. */
@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderMixin {
    @Shadow @Final private LongSet pendingChunks;
    @Unique private final ChunkMotion keel$motion = new ChunkMotion();
    @Unique private ChunkPriority keel$priority;
    @Unique private int keel$batches;

    @Inject(method = "sendNextChunks", at = @At("HEAD"), cancellable = true)
    private void keel$prepare(ServerPlayer player, CallbackInfo ci) {
        keel$priority = null;
        if (!KeelMod.config().prioritizeChunks()) {
            return;
        }
        keel$motion.sample(player.tickCount, player.getX(), player.getZ());
        if (pendingChunks.isEmpty()) {
            return;
        }
        var connection = ((ServerListenerAccessor) player.connection).keel$connection();
        if (!(((ConnectionAccessor) connection).keel$channel() instanceof QuicChannel quic)) {
            return;
        }
        var stats = quic.quicStats();
        if (!quic.isWritable() || (stats != null && stats.recovering())) {
            ci.cancel();
            return;
        }
        var center = player.chunkPosition();
        var view = player.getLookAngle();
        keel$priority = keel$motion.priority(center.x, center.z, view.x, view.z,
                stats == null ? 0 : stats.rttMicros());
    }

    @ModifyArg(method = "collectChunksToSend", index = 1,
            at = @At(value = "INVOKE", target = "Lcom/google/common/collect/Comparators;least(ILjava/util/Comparator;)Ljava/util/stream/Collector;", remap = false))
    private Comparator<Long> keel$select(Comparator<Long> original) {
        var priority = keel$priority;
        // Periodically give the nearest off-screen chunks the vanilla opportunity.
        if (priority == null || ++keel$batches % 8 == 0) {
            return original;
        }
        return Comparator.comparingDouble(pos -> priority.score(ChunkPos.getX(pos), ChunkPos.getZ(pos)));
    }

    @ModifyArg(method = "collectChunksToSend", index = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;sorted(Ljava/util/Comparator;)Ljava/util/stream/Stream;", remap = false))
    private Comparator<LevelChunk> keel$order(Comparator<LevelChunk> original) {
        var priority = keel$priority;
        return priority == null ? original : Comparator.comparingDouble(chunk ->
                priority.score(chunk.getPos().x, chunk.getPos().z));
    }
}
