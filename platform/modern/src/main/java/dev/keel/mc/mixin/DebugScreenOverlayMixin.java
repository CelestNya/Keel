package dev.keel.mc.mixin;

import dev.keel.mc.client.KeelDebugInfo;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/** Appends the connection's transport statistics to the F3 screen. */
@Mixin(DebugScreenOverlay.class)
abstract class DebugScreenOverlayMixin {
    @Inject(method = "getGameInformation", at = @At("RETURN"))
    private void keel$appendNetwork(CallbackInfoReturnable<List<String>> cir) {
        KeelDebugInfo.append(cir.getReturnValue());
    }
}
