package dev.keel.mc.mixin;

import dev.keel.mc.client.RecoveryOverlay;
import dev.keel.mc.client.TrafficOverlay;
//? if deltatracker {
import net.minecraft.client.DeltaTracker;
//?}
//? if separatehud {
/*import net.minecraft.client.gui.Hud;
*///?} else {
import net.minecraft.client.gui.Gui;
//?}
//? if extracthud {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else {
import net.minecraft.client.gui.GuiGraphics;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if separatehud {
/*@Mixin(Hud.class)
*///?} else if srg {
/*@Mixin(targets = "net.minecraftforge.client.gui.overlay.ForgeGui", remap = false)
*///?} else {
@Mixin(Gui.class)
//?}
abstract class GuiMixin {
    @Unique private final RecoveryOverlay keel$recovery = new RecoveryOverlay();
    @Unique private final TrafficOverlay keel$traffic = new TrafficOverlay();

    //? if extracthud && !deltatracker {
    /*@Inject(method = "extractRenderState", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphicsExtractor graphics, CallbackInfo ci) {
    *///?} else if extracthud {
    /*@Inject(method = "extractRenderState", at = @At("TAIL"))
    private void keel$renderOverlays(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
    *///?} else if srg {
    /*@Inject(method = "m_280421_", at = @At("TAIL"), remap = false)
    private void keel$renderOverlays(GuiGraphics graphics, float delta, CallbackInfo ci) {
    *///?} else if !deltatracker {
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
