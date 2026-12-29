package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.keel.core.chunk.ChunkPriority;
import dev.keel.mc.KeelMod;
import dev.keel.netty.KeelSession;
//? if <1.18 {
/*import net.minecraft.network.protocol.Packet;
*///?} else {
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
//?}
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
//? if >=1.18 {
import org.apache.commons.lang3.mutable.MutableObject;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Before 1.20.2 the server sends immediately, without batch ACKs. Sort new tracking requests within this call only. */
// Mixin only allows INVOKE searches in a method overwritten at a lower priority.
@Mixin(value = ChunkMap.class, priority = 1001)
abstract class TrackingOrderMixin {
    @Shadow protected abstract void updateChunkTracking(ServerPlayer player, ChunkPos pos,
            //? if <1.18 {
            /*Packet<?>[] packet, boolean before, boolean after);
            *///?} else {
            MutableObject<ClientboundLevelChunkWithLightPacket> packet, boolean before, boolean after);
            //?}

    // Keep additions local to this invocation: a tracking callback can move another player.
    // Pluto moves both call sites into its own helpers. Leave its spiral order intact in that case.
    @Redirect(method = {"updatePlayerStatus", "move"}, require = 0, expect = 0, at = @At(value = "INVOKE",
            //? if <1.18 {
            /*target = "Lnet/minecraft/server/level/ChunkMap;updateChunkTracking(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;[Lnet/minecraft/network/protocol/Packet;ZZ)V"))
            *///?} else {
            target = "Lnet/minecraft/server/level/ChunkMap;updateChunkTracking(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;Lorg/apache/commons/lang3/mutable/MutableObject;ZZ)V"))
            //?}
    private void keel$track(ChunkMap map, ServerPlayer player, ChunkPos pos,
            //? if <1.18 {
            /*Packet<?>[] packet, boolean before, boolean after,
            *///?} else {
            MutableObject<ClientboundLevelChunkWithLightPacket> packet, boolean before, boolean after,
            //?}
            @Share("additions") LocalRef<List<ChunkPos>> additions) {
        if (!before && after && KeelMod.config().prioritizeChunks()) {
            var connection = ((ServerListenerAccessor) player.connection).keel$connection();
            if (KeelSession.active(((ConnectionAccessor) connection).keel$channel())) {
                if (additions.get() == null) additions.set(new ArrayList<>());
                additions.get().add(pos);
                return;
            }
        }
        updateChunkTracking(player, pos, packet, before, after);
    }

    @Inject(method = "updatePlayerStatus", at = @At("RETURN"))
    private void keel$joined(ServerPlayer player, boolean added, CallbackInfo ci,
            @Share("additions") LocalRef<List<ChunkPos>> additions) {
        keel$flush(player, additions.get());
    }

    @Inject(method = "move", at = @At("RETURN"))
    private void keel$moved(ServerPlayer player, CallbackInfo ci,
            @Share("additions") LocalRef<List<ChunkPos>> additions) {
        keel$flush(player, additions.get());
    }

    @Unique private void keel$flush(ServerPlayer player, List<ChunkPos> positions) {
        if (positions == null) return;
        var center = player.chunkPosition();
        var look = player.getLookAngle();
        var order = new ChunkPriority(center.x, center.z, look.x, look.z);
        positions.sort(Comparator.comparingDouble(pos -> order.score(pos.x, pos.z)));
        //? if <1.18 {
        /*for (var pos : positions) updateChunkTracking(player, pos, new Packet<?>[2], false, true);
        *///?} else {
        for (var pos : positions) updateChunkTracking(player, pos, new MutableObject<>(), false, true);
        //?}
    }
}
