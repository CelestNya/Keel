package dev.keel.mc.mixin;

import dev.keel.mc.client.RecoveryOverlay;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
abstract class GuiMixin {
    @Unique private final RecoveryOverlay keel$recovery = new RecoveryOverlay();

    @Inject(method = "render", at = @At("TAIL"))
    private void keel$renderRecovery(GuiGraphics graphics, DeltaTracker delta, CallbackInfo ci) {
        keel$recovery.render(graphics);
    }
}
