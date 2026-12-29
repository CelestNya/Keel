package dev.keel.mc.client;

import net.minecraft.client.Minecraft;
//? if >=1.20 {
//? if extracthud {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else {
import net.minecraft.client.gui.GuiGraphics;
//?}
//?}
//? if utilpackage {
/*import net.minecraft.util.Util;
*///?} else {
import net.minecraft.Util;
//?}

/** Render-thread state scoped to one play session. Never replaces vanilla action bar messages. */
public final class RecoveryOverlay {
    private String message;
    private boolean retrying;

    //? if <1.20 {
    /*public void render(PoseGraphics graphics) {
    *///?} else if extracthud {
    /*public void render(GuiGraphicsExtractor graphics) {
    *///?} else {
    public void render(GuiGraphics graphics) {
    //?}
        Minecraft game = Minecraft.getInstance();
        //? if separatehud {
        /*boolean hidden = game.gui.hud.isHidden();
        *///?} else {
        boolean hidden = game.options.hideGui;
        //?}
        if (game.getConnection() == null || hidden || !TrafficOverlay.MONITOR.notice(Util.getMillis())) {
            message = null;
            return;
        }
        boolean recovering = TrafficOverlay.MONITOR.recovering();
        if (message == null || retrying != recovering) {
            retrying = recovering;
            message = TrafficOverlay.label(recovering ? "keel.recovery.retrying" : "keel.recovery.restored");
        }
        int center = graphics.guiWidth() / 2;
        int halfWidth = game.font.width(message) / 2 + 6;
        int top = graphics.guiHeight() - 87;
        graphics.fill(center - halfWidth, top, center + halfWidth, top + 15, 0xB0000000);
        int color = recovering ? 0xFFFFCC66 : 0xFF80E6AC;
        //? if extracthud {
        /*graphics.centeredText(game.font, message, center, top + 3, color);
        *///?} else {
        graphics.drawCenteredString(game.font, message, center, top + 3, color);
        //?}
    }
}
