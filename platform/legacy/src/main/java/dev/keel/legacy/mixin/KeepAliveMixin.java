package dev.keel.legacy.mixin;

import dev.keel.legacy.TrackingOrder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_3244", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.network.play.ServerPlayNetHandler", remap = false)
//?}
abstract class KeepAliveMixin {
    @ModifyConstant(method = {"func_73660_a", "method_18784"}, constant = @Constant(longValue = 15000L), require = 0)
    private long keel$deadline(long vanilla) { return TrackingOrder.deadline(vanilla, this); }
}
