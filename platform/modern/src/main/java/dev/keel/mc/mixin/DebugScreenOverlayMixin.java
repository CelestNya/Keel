package dev.keel.mc.mixin;

import dev.keel.mc.client.KeelDebugInfo;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if >=1.21.9 {
/*import org.spongepowered.asm.mixin.injection.ModifyArg;
*///?} else {
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?}

import java.util.List;

/** Appends the connection's transport statistics to the F3 screen. */
@Mixin(DebugScreenOverlay.class)
abstract class DebugScreenOverlayMixin {
    //? if >=26.4 {
    /*@ModifyArg(method = "extractRenderState", index = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;addToGroup(Lnet/minecraft/client/gui/components/debug/DebugGroup;Ljava/util/Collection;)V"))
    private java.util.Collection<String> keel$appendNetwork(java.util.Collection<String> lines) {
        var copy = new java.util.ArrayList<>(lines);
        KeelDebugInfo.append(copy);
        return copy;
    }
    *///?} else if >=26.3 {
    /*@ModifyArg(method = "extractRenderState", index = 1, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;extractLines(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Ljava/util/List;ZI)V"))
    private List<String> keel$appendNetwork(List<String> lines) {
        KeelDebugInfo.append(lines);
        return lines;
    }
    *///?} else if extracthud {
    /*@ModifyArg(method = "extractRenderState", index = 1, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;extractLines(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Ljava/util/List;Z)V"))
    private List<String> keel$appendNetwork(List<String> lines) {
        KeelDebugInfo.append(lines);
        return lines;
    }
    *///?} else if >=1.21.9 {
    /*@ModifyArg(method = "render", index = 1, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;renderLines(Lnet/minecraft/client/gui/GuiGraphics;Ljava/util/List;Z)V"))
    private List<String> keel$appendNetwork(List<String> lines) {
        var copy = new java.util.ArrayList<>(lines);
        KeelDebugInfo.append(copy);
        return copy;
    }
    *///?} else {
    @Inject(method = "getGameInformation", at = @At("RETURN"))
    private void keel$appendNetwork(CallbackInfoReturnable<List<String>> cir) {
        KeelDebugInfo.append(cir.getReturnValue());
    }
    //?}
}
