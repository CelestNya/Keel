package dev.keel.mc.mixin;

import dev.keel.mc.client.RecoveryOverlay;
import dev.keel.mc.client.TrafficOverlay;
//? if >=1.21 {
import net.minecraft.client.DeltaTracker;
//?}
//? if >=26.3 {
/*import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else {
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.3 {
/*@Mixin(Hud.class)
*///?} else if <1.20.2 && !fabric {
/*@Mixin(targets = "net.minecraftforge.client.gui.overlay.ForgeGui", remap = false)
*///?} else {
@Mixin(Gui.class)
//?}
abstract class GuiMixin {
    @Unique private final RecoveryOverlay keel$recovery = new RecoveryOverlay();
    @Unique private final TrafficOverlay keel$traffic = new TrafficOverlay();

    //? if >=26.4 {
    /*@Inject(method = "extractRenderState", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphicsExtractor graphics, CallbackInfo ci) {
    *///?} else if >=26.3 {
    /*@Inject(method = "extractRenderState", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
    *///?} else if <1.20.2 && !fabric {
    /*@Inject(method = "m_280421_", at = @At("TAIL"), remap = false)
    private void keel$renderOverlays(GuiGraphics graphics, float delta, CallbackInfo ci) {
    *///?} else if <1.20.2 {
    /*@Inject(method = "render", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphics graphics, float delta, CallbackInfo ci) {
    *///?} else {
    @Inject(method = "render", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphics graphics, DeltaTracker delta, CallbackInfo ci) {
    //?}
        keel$traffic.render(graphics);
        keel$recovery.render(graphics);
    }
}
