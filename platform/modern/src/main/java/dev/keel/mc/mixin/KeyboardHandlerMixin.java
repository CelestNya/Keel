package dev.keel.mc.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.platform.InputConstants;
import dev.keel.mc.client.TrafficOverlay;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
//? if keyevent {
/*import net.minecraft.client.input.KeyEvent;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Let vanilla handle the debug modifier, including suppressing F3 on release. */
@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
    @ModifyExpressionValue(method = "keyPress", at = @At(value = "INVOKE",
            //? if keyevent {
            /*target = "Lnet/minecraft/client/KeyboardHandler;handleDebugKeys(Lnet/minecraft/client/input/KeyEvent;)Z"))
    private boolean keel$debugKey(boolean handled, long window, int action, KeyEvent key) {
        if (handled || TrafficOverlay.screenOpen(Minecraft.getInstance()) || !TrafficOverlay.TOGGLE.matches(key)) {
            *///?} else {
            target = "Lnet/minecraft/client/KeyboardHandler;handleDebugKeys(I)Z"))
    private boolean keel$debugKey(boolean handled, long window, int key, int scan, int action, int modifiers) {
        //? if =1.21.1 {
        if (!handled && Minecraft.getInstance().screen == null && dev.keel.mc.client.ConfigScreen.OPEN.matches(key, scan)) {
            if (action == InputConstants.PRESS) dev.keel.mc.client.ConfigScreen.local();
            return true;
        }
        //?}
        if (handled || TrafficOverlay.screenOpen(Minecraft.getInstance()) || !TrafficOverlay.TOGGLE.matches(key, scan)) {
            //?}
            return handled;
        }
        if (action == InputConstants.PRESS) {
            TrafficOverlay.toggle();
        }
        return true;
    }
}
