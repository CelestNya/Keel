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
//? if <1.20 {
/*import com.mojang.blaze3d.vertex.PoseStack;
import dev.keel.mc.client.PoseGraphics;
*///?} else if extracthud {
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
*///?} else if srg && <1.19 {
/*@Mixin(targets = "net.minecraftforge.client.gui.ForgeIngameGui", remap = false)
*///?} else if srg {
/*@Mixin(targets = "net.minecraftforge.client.gui.overlay.ForgeGui", remap = false)
*///?} else {
@Mixin(Gui.class)
//?}
abstract class GuiMixin {
    @Unique private final RecoveryOverlay keel$recovery = new RecoveryOverlay();
    @Unique private final TrafficOverlay keel$traffic = new TrafficOverlay();

    //? if <1.20 && srg {
    /*@Inject(method = "m_93030_", at = @At("TAIL"), remap = false)
    private void keel$renderOverlays(PoseStack pose, float delta, CallbackInfo ci) {
        var graphics = new PoseGraphics(pose);
    *///?} else if <1.20 {
    /*@Inject(method = "render", at = @At("TAIL"))
    private void keel$renderOverlays(PoseStack pose, float delta, CallbackInfo ci) {
        var graphics = new PoseGraphics(pose);
    *///?} else if extracthud && !deltatracker {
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
