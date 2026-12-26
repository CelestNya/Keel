package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.keel.core.chunk.ChunkMotion;
import dev.keel.core.chunk.ChunkPacer;
import dev.keel.core.chunk.ChunkPriority;
import dev.keel.core.chunk.FlightDeferral;
import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.TerrainSource;
import dev.keel.netty.KeelSession;
import dev.keel.netty.QuicChannel;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkTrackingView;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Comparator;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/** Rank pending Keel chunks; only QUIC provides congestion window and RTT samples. */
@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderMixin {
    @Shadow @Final private LongSet pendingChunks;
    @Shadow private int unacknowledgedBatches;
    @Unique private ChunkPacer keel$pacer;
    @Unique private int keel$limit;
    @Unique private int keel$tick;
    @Unique private long keel$cursor;
    @Unique private final ChunkMotion keel$motion = new ChunkMotion();
    @Unique private ChunkPriority keel$priority;
    @Unique private FlightDeferral keel$flight;
    @Unique private FlightDeferral.View keel$view;
    @Unique private int keel$batches;
    @Unique private long keel$tcpProbe;
    @Unique private int keel$tcpWindow;

    @ModifyExpressionValue(method = "markChunkPendingToSend", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongSet;add(J)Z", remap = false))
    private boolean keel$ready(boolean added, LevelChunk chunk) {
        if (added && keel$flight != null) {
            //? if >=26.3 {
            /*long pos = chunk.getPos().pack();
            *///?} else {
            long pos = chunk.getPos().toLong();
            //?}
            keel$flight.ready(pos, chunk.getLevel().getServer().getTickCount());
        }
        return added;
    }

    @Inject(method = "sendNextChunks", at = @At("HEAD"), cancellable = true)
    private void keel$prepare(ServerPlayer player, CallbackInfo ci) {
        keel$priority = null;
        keel$view = null;
        if (!KeelMod.config().prioritizeChunks()) {
            keel$flight = null;
            return;
        }
        boolean flying = KeelMod.config().flightDeferral() && !player.onGround() && !player.isChangingDimension()
                && (player.isFallFlying() || player.getAbilities().flying);
        keel$motion.sample(player.tickCount, player.getX(), player.getY(), player.getZ(), flying);
        if (!keel$motion.canDefer()) {
            keel$flight = null;
        }
        if (pendingChunks.isEmpty() && !keel$motion.canDefer()) {
            return;
        }
        var connection = ((ServerListenerAccessor) player.connection).keel$connection();
        var channel = ((ConnectionAccessor) connection).keel$channel();
        if (!KeelSession.active(channel)) {
            return;
        }
        // Start observing new arrivals even while the queue is empty or pacing is paused.
        if (keel$motion.canDefer() && keel$flight == null) {
            keel$flight = new FlightDeferral();
        }
        if (pendingChunks.isEmpty()) {
            return;
        }
        QuicChannel quic = channel instanceof QuicChannel q ? q : null;
        var stats = quic == null ? null : quic.quicStats();
        if (!channel.isWritable() || (stats != null && stats.recovering())
                || (quic == null && keel$tcpWindow > 0 && unacknowledgedBatches >= keel$tcpWindow)) {
            ci.cancel();
            return;
        }
        var server = player.level().getServer();
        if (quic != null && keel$pacer == null) {
            var pool = ((TerrainSource) server.getConnection()).keel$terrainPool();
            keel$pacer = new ChunkPacer(KeelMod.config().congestion(), pool, KeelMod.config().targetQueueMillis());
        }
        keel$tick = server.getTickCount();
        keel$cursor = quic == null ? 0 : quic.wireBytesSent();
        keel$limit = stats == null ? Integer.MAX_VALUE : keel$pacer.limit(keel$tick, keel$cursor,
                stats.rttMicros(), stats.minRttMicros(), stats.congestionWindow(), unacknowledgedBatches,
                quic.interacting(), stats.queuedBytes(), stats.udpBytesSent());
        if (quic != null) quic.setBandwidthLimited(stats != null && keel$pacer.bandwidthLimited());
        if (keel$limit == 0) {
            ci.cancel();
            return;
        }
        var center = player.chunkPosition();
        if (keel$flight != null && player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracking
                && center.equals(tracking.center())) {
            keel$view = tracking::contains;
        }
        var view = player.getLookAngle();
        //? if >=26.3 {
        /*keel$priority = keel$motion.priority(center.x(), center.z(), view.x, view.z,
        *///?} else {
        keel$priority = keel$motion.priority(center.x, center.z, view.x, view.z,
        //?}
                stats == null ? 0 : stats.rttMicros());
    }

    // Filter before least() on constrained batches and before chunk lookup on full batches.
    @ModifyExpressionValue(method = "collectChunksToSend", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongSet;stream()Ljava/util/stream/Stream;", remap = false))
    private Stream<Long> keel$candidates(Stream<Long> pending) {
        return keel$view == null ? pending : pending.filter(this::keel$eligible);
    }

    @ModifyExpressionValue(method = "collectChunksToSend", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongSet;longStream()Ljava/util/stream/LongStream;", remap = false))
    private LongStream keel$allCandidates(LongStream pending) {
        return keel$view == null ? pending : pending.filter(this::keel$eligible);
    }

    @Unique
    private boolean keel$eligible(long pos) {
        return !keel$flight.recent(pos, keel$tick)
                || !keel$priority.expires(ChunkPos.getX(pos), ChunkPos.getZ(pos), keel$view);
    }

    @ModifyArg(method = "collectChunksToSend", index = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;floor(F)I"))
    private float keel$cap(float quota) {
        return keel$priority == null ? quota : Math.min(quota, keel$limit);
    }

    @Inject(method = "collectChunksToSend", at = @At("RETURN"))
    private void keel$sample(CallbackInfoReturnable<List<LevelChunk>> result) {
        if (keel$priority != null && keel$pacer != null) {
            keel$pacer.sent(keel$tick, keel$cursor, result.getReturnValue().size());
        } else if (keel$priority != null && unacknowledgedBatches == 0 && !result.getReturnValue().isEmpty()) {
            keel$tcpProbe = System.nanoTime();
        }
    }

    // Sample only the first batch after the queue drains. Queued batches would
    // inflate the estimate and allow an ever larger backlog on slow links.
    @Inject(method = "onChunkBatchReceivedByClient", at = @At("HEAD"))
    private void keel$tcpAck(float requested, CallbackInfo ci) {
        if (keel$tcpProbe == 0) return;
        long elapsed = System.nanoTime() - keel$tcpProbe;
        keel$tcpProbe = 0;
        keel$tcpWindow = (int) Math.max(3, Math.min(10, 1 + elapsed / 50_000_000L));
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
                //? if >=26.3 {
                /*priority.score(chunk.getPos().x(), chunk.getPos().z()));
                *///?} else {
                priority.score(chunk.getPos().x, chunk.getPos().z));
                //?}
    }
}
