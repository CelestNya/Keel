package dev.keel.legacy.mixin;

import dev.keel.legacy.TrackingOrder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_3898", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.world.server.ChunkManager", remap = false)
//?}
abstract class TrackingMixin {
    @Unique private TrackingOrder keel$order;
    @Unique private Object keel$player;
    @Unique private int keel$depth;

    @Inject(method = {"func_219234_a", "method_18714"}, at = @At("HEAD"))
    private void keel$join(@Coerce Object player, boolean add, CallbackInfo ci) { keel$begin(player, add); }

    @Inject(method = {"func_219183_a", "method_18713"}, at = @At("HEAD"))
    private void keel$move(@Coerce Object player, CallbackInfo ci) { keel$begin(player, true); }

    @Unique private void keel$begin(Object player, boolean add) {
        if (++keel$depth == 1 && add) keel$player = player;
    }

    @Inject(method = {"func_219199_a", "method_17241"}, at = @At("HEAD"), cancellable = true)
    private void keel$track(@Coerce Object player, @Coerce Object pos,
                            //? if fabric {
                            /*net.minecraft.class_2596[] packets,
                            *///?} else {
                            net.minecraft.network.IPacket[] packets,
                            //?}
                            boolean before, boolean after, CallbackInfo ci) {
        if (keel$depth != 1 || player != keel$player || before || !after) return;
        if (keel$order == null) keel$order = TrackingOrder.begin(player);
        if (keel$order == null) keel$player = null;
        else if (keel$order.add(this, pos, packets)) ci.cancel();
    }

    @Inject(method = {"func_219234_a", "method_18714", "func_219183_a", "method_18713"}, at = @At("RETURN"))
    private void keel$finish(CallbackInfo ci) {
        if (--keel$depth != 0) return;
        TrackingOrder order = keel$order;
        Object player = keel$player;
        keel$order = null;
        keel$player = null;
        if (order != null) order.flush(this, player);
    }
}
