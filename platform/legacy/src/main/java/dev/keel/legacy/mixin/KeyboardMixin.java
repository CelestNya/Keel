package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_309", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.client.KeyboardListener", remap = false)
//?}
abstract class KeyboardMixin {
    @Unique private int keel$scan;
    @Unique private boolean keel$repeat;

    @Inject(method = {"func_197961_a", "method_1466"}, at = @At("HEAD"))
    private void keel$input(long window, int key, int scan, int action, int modifiers, CallbackInfo ci) {
        keel$scan = scan;
        keel$repeat = action == 2;
    }

    @Inject(method = {"func_197962_c", "method_1468"}, at = @At("RETURN"), cancellable = true)
    private void keel$debugKey(int code, CallbackInfoReturnable<Boolean> ci) {
        if (!ci.getReturnValueZ() && LegacyHud.debugKey(false, code, keel$scan, keel$repeat)) ci.setReturnValue(true);
    }
}
