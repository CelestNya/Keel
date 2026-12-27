package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_329", remap = false)
*///?} else {
@Mixin(targets = "net.minecraftforge.client.gui.ForgeIngameGui", remap = false)
//?}
abstract class HudMixin {
    @Inject(method = {"func_238445_a_", "method_1753"}, at = @At("TAIL"))
    private void keel$render(@Coerce Object stack, float partialTick, CallbackInfo ci) { LegacyHud.render(stack); }
}
