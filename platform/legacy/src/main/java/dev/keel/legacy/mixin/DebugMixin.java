package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_340", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.client.gui.overlay.DebugOverlayGui", remap = false)
//?}
abstract class DebugMixin {
    @Inject(method = {"func_209011_c", "method_1835"}, at = @At("RETURN"))
    private void keel$debug(CallbackInfoReturnable<List<String>> ci) {
        LegacyHud.appendDebug(ci.getReturnValue());
    }
}
