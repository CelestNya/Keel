package dev.keel.legacy.mixin;

import dev.keel.legacy.LegacyHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if fabric {
/*@Mixin(targets = "net.minecraft.class_746", remap = false)
*///?} else {
@Mixin(targets = "net.minecraft.client.entity.player.ClientPlayerEntity", remap = false)
//?}
abstract class ChatMixin {
    @Inject(method = {"func_71165_d", "method_3142"}, at = @At("HEAD"), cancellable = true)
    private void keel$editor(String message, CallbackInfo ci) {
        if (LegacyHud.command(message)) ci.cancel();
    }
}
