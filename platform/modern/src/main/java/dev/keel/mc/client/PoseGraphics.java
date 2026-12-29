//? if <1.20 {
/*package dev.keel.mc.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;

// Adapt the pre-GuiGraphics HUD to the same drawing operations.
public record PoseGraphics(PoseStack pose) {
    int guiWidth() { return Minecraft.getInstance().getWindow().getGuiScaledWidth(); }
    int guiHeight() { return Minecraft.getInstance().getWindow().getGuiScaledHeight(); }

    void fill(int left, int top, int right, int bottom, int color) {
        GuiComponent.fill(pose, left, top, right, bottom, color);
    }

    void drawCenteredString(Font font, String text, int x, int y, int color) {
        GuiComponent.drawCenteredString(pose, font, text, x, y, color);
    }

    void drawString(Font font, String text, int x, int y, int color, boolean shadow) {
        if (shadow) font.drawShadow(pose, text, x, y, color);
        else font.draw(pose, text, x, y, color);
    }
}
*///?}
