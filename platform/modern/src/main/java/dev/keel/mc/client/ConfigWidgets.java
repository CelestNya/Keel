package dev.keel.mc.client;

import dev.keel.core.config.ConfigEditor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.ChatFormatting;
//? if <1.20 {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?} else if extracthud {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else {
import net.minecraft.client.gui.GuiGraphics;
//?}

import java.util.List;
import java.util.function.Function;

/** Native screen, text, input and graphics API boundaries. No configuration policy lives here. */
abstract class ConfigWidgets extends Screen {
    protected final ConfigEditor editor;
    private Component hovered;

    ConfigWidgets(ConfigEditor editor) {
        super(literal(editor.text("title")));
        this.editor = editor;
    }

    public static Screen current() {
        //? if separatehud {
        /*return Minecraft.getInstance().gui.screen();
        *///?} else {
        return Minecraft.getInstance().screen;
        //?}
    }

    static void open(Screen screen) {
        //? if separatehud {
        /*Minecraft.getInstance().gui.setScreen(screen);
        *///?} else {
        Minecraft.getInstance().setScreen(screen);
        //?}
    }

    void refreshWidgets() {
        //? if <1.19 {
        /*init(minecraft, width, height);
        *///?} else {
        rebuildWidgets();
        //?}
    }

    static MutableComponent literal(String text) {
        //? if <1.19 {
        /*return new net.minecraft.network.chat.TextComponent(text);
        *///?} else {
        return Component.literal(text);
        //?}
    }

    static Button button(int x, int y, int w, Component label, Button.OnPress press) {
        //? if <1.19.3 {
        /*return new Button(x, y, w, 20, label, press);
        *///?} else {
        return Button.builder(label, press).bounds(x, y, w, 20).build();
        //?}
    }

    static CycleButton.Builder<String> cycle(Function<String, Component> label, List<String> values, String initial) {
        //? if >=1.21.11 {
        /*return CycleButton.builder(label, initial).withValues(values);
        *///?} else {
        return CycleButton.builder(label).withValues(values).withInitialValue(initial);
        //?}
    }

    static void hint(EditBox box, String hint) {
        //? if <1.19.3 {
        /*box.setSuggestion(box.getValue().isEmpty() ? hint : "");
        *///?} else {
        box.setHint(literal(hint).withStyle(ChatFormatting.GRAY));
        //?}
    }

    static void position(AbstractWidget widget, int x, int y) {
        //? if <1.19.3 {
        /*widget.x = x;
        widget.y = y;
        *///?} else {
        widget.setPosition(x, y);
        //?}
    }

    void tooltip(Component component) { hovered = component; }

    //? if <1.20 {
    /*@Override public void render(PoseStack pose, int mx, int my, float delta) {
        renderBackground(pose);
        super.render(pose, mx, my, delta);
        var g = new PoseGraphics(pose);
    *///?} else if extracthud && >=26.4 {
    /*@Override public void extractRenderState(GuiGraphicsExtractor g) {
        super.extractRenderState(g);
        int mx = g.mouseX(), my = g.mouseY();
    *///?} else if extracthud {
    /*@Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        super.extractRenderState(g, mx, my, delta);
    *///?} else {
    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        //? if <1.20.2 {
        /*renderBackground(g);
        *///?}
        super.render(g, mx, my, delta);
    //?}
        if (!editor.tabs()) center(g, editor.text(ConfigEditor.id(editor.scope())), 8, 0xffffffff);
        if (editor.matches().isEmpty()) center(g, editor.text("no_results"), 74, 0xffaaaaaa);
        center(g, editor.status(), height - 41, editor.statusColor());
        if (hovered == null) return;
        var lines = font.split(hovered, Math.min(240, width - 38));
        //? if <1.20 {
        /*renderTooltip(pose, lines, mx, my);
        *///?} else if matrixstack2d {
        /*g.setTooltipForNextFrame(font, lines, mx, my);
        *///?} else {
        g.renderTooltip(font, lines, mx, my);
        //?}
        hovered = null;
    }

    //? if <1.20 {
    /*private void center(PoseGraphics g, String text, int y, int color) {
    *///?} else if extracthud {
    /*private void center(GuiGraphicsExtractor g, String text, int y, int color) {
    *///?} else {
    private void center(GuiGraphics g, String text, int y, int color) {
    //?}
        //? if extracthud {
        /*g.centeredText(font, text, width / 2, y, color);
        *///?} else {
        g.drawCenteredString(font, text, width / 2, y, color);
        //?}
    }

    /** Normalize list entries to their content rectangle before laying out controls. */
    abstract class Row extends net.minecraft.client.gui.components.ContainerObjectSelectionList.Entry<Row> {
        @Override public abstract List<? extends AbstractWidget> children();
        @Override public List<? extends AbstractWidget> narratables() { return children(); }

        abstract void layout(int x, int y, int w, int mx, boolean hovered);
        abstract void draw(DrawText text);

        //? if <1.20 {
        /*@Override public void render(PoseStack g, int index, int y, int x, int w, int h, int mx, int my,
                                     boolean hovered, float delta) {
        *///?} else if extracthud && >=26.4 {
        /*@Override public void extractContent(GuiGraphicsExtractor g, boolean hovered) {
            int mx = g.mouseX();
        *///?} else if extracthud {
        /*@Override public void extractContent(GuiGraphicsExtractor g, int mx, int my, boolean hovered, float delta) {
        *///?} else if keyevent {
        /*@Override public void renderContent(GuiGraphics g, int mx, int my, boolean hovered, float delta) {
        *///?} else {
        @Override public void render(GuiGraphics g, int index, int y, int x, int w, int h, int mx, int my,
                                     boolean hovered, float delta) {
        //?}
            //? if keyevent {
            /*int x = getContentX(), y = getContentY(), w = getContentWidth();
            *///?}
            layout(x, y, w, mx, hovered);
            //? if <1.20 {
            /*draw((s, left, top, color) -> font.drawShadow(g, s, left, top, color));
            *///?} else if extracthud {
            /*draw((s, left, top, color) -> g.text(font, s, left, top, color, true));
            *///?} else {
            draw((s, left, top, color) -> g.drawString(font, s, left, top, color));
            //?}
            for (AbstractWidget child : children()) {
                //? if extracthud && >=26.4 {
                /*child.extractRenderState(g);
                *///?} else if extracthud {
                /*child.extractRenderState(g, mx, my, delta);
                *///?} else {
                child.render(g, mx, my, delta);
                //?}
            }
        }
    }

    interface DrawText {
        void at(String value, int x, int y, int color);
    }
}
