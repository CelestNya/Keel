package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_315", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.client.GameSettings", remap = false)
//?}
abstract class OptionsMixin {
    @Inject(method = {"func_74300_a", "method_1636"}, at = @At("HEAD"))
    private void keel$keys(CallbackInfo ci) { LegacyHud.register(this); }
}
