package dev.nettest.mc.mixin;

import dev.nettest.mc.client.NetTestDebugInfo;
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
    private void nettest$appendNetwork(CallbackInfoReturnable<List<String>> cir) {
        NetTestDebugInfo.append(cir.getReturnValue());
    }
}
