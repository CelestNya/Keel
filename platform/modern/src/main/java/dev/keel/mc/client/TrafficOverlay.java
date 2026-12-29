package dev.keel.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.ServerTraffic;
import dev.keel.netty.TrafficFeed;
import dev.keel.netty.TrafficLabels;
import dev.keel.netty.TrafficMonitor;
import dev.keel.netty.TrafficTable;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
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
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;

/** Personal and operator-only server stream comparisons. UDP includes transport overhead and stays separate. */
public final class TrafficOverlay {
    public static final KeyMapping TOGGLE = new KeyMapping("key.keel.traffic", InputConstants.KEY_K,
            //? if debugcategory {
            /*KeyMapping.Category.DEBUG);
            *///?} else if keycategories {
            /*KeyMapping.Category.MISC);
            *///?} else {
            KeyMapping.CATEGORY_MISC);
            //?}

    public static final KeyMapping DIRECT = new KeyMapping("key.keel.direct", InputConstants.KEY_BACKSLASH,
            //? if keycategories {
            /*KeyMapping.Category.MISC);
            *///?} else {
            KeyMapping.CATEGORY_MISC);
            //?}

    static final TrafficMonitor MONITOR = new TrafficMonitor();
    private static final TrafficLabels FALLBACK = new TrafficLabels();
    private static boolean visible;
    private boolean directDown;
    private Language language;
    private ServerTraffic.Snapshot server;

    public static void toggle() {
        visible = !visible;
    }

    public static boolean screenOpen(Minecraft game) {
        //? if separatehud {
        /*return game.gui.screen() != null;
        *///?} else {
        return game.screen != null;
        //?}
    }

    static String label(String key, Object... args) {
        String translated = I18n.get(key, args);
        return key.equals(translated) ? FALLBACK.get(Minecraft.getInstance().options.languageCode, key, args) : translated;
    }

    //? if <1.20 {
    /*public void render(PoseGraphics graphics) {
    *///?} else if extracthud {
    /*public void render(GuiGraphicsExtractor graphics) {
    *///?} else {
    public void render(GuiGraphics graphics) {
    //?}
        Minecraft game = Minecraft.getInstance();
        //? if separatehud {
        /*boolean hidden = game.gui.hud.isHidden() || screenOpen(game);
        *///?} else {
        boolean hidden = game.options.hideGui || screenOpen(game);
        //?}
        // The direct binding is independent of debug-key dispatch.
        boolean click = false;
        while (DIRECT.consumeClick()) click = true;
        if (click && !directDown && !hidden) toggle();
        directDown = DIRECT.isDown();
        var listener = game.getConnection();
        if (listener == null) return;
        var connection = listener.getConnection();
        var channel = ((ConnectionAccessor) connection).keel$channel();
        var metrics = ConnectionMetrics.of(channel);
        MONITOR.sample(metrics, metrics == null && connection.isMemoryConnection(), Util.getMillis());
        //? if !debugoverlay {
        /*hidden |= game.options.renderDebug;
        *///?} else {
        hidden |= game.getDebugOverlay().showDebugScreen();
        //?}
        TrafficTable table = MONITOR.table();
        boolean viewing = visible && !hidden;
        var snapshot = metrics == null ? null : TrafficFeed.view(channel, viewing);
        if (viewing && connection.isMemoryConnection()) {
            var integrated = game.getSingleplayerServer();
            if (integrated != null && integrated.getPlayerList() instanceof ServerTraffic.Source source) {
                snapshot = source.keel$hostTraffic();
            }
        }
        if (snapshot != server) {
            server = snapshot;
            table.clear();
        }
        if (hidden || !visible) return;
        Font font = game.font;
        if (table.size() == 0 || language != Language.getInstance()) {
            language = Language.getInstance();
            MONITOR.layout(TrafficOverlay::label, metrics, server);
            table.measure(font::width);
        }
        float scale = table.scale(graphics.guiWidth(), graphics.guiHeight());
        if (scale <= 0) return;
        //? if matrixstack2d {
        /*graphics.nextStratum();
        graphics.pose().pushMatrix().scale(scale, scale);
        *///?} else {
        graphics.pose().pushPose();
        graphics.pose().scale(scale, scale, 1);
        //?}
        for (int r = 0; r < table.size(); r++) {
            TrafficTable.Row row = table.row(r);
            int y = row.y();
            graphics.fill(2, y - 1, 6 + row.width(), y + TrafficTable.LINE - 1, TrafficTable.BACKGROUND);
            for (int i = 0; i < row.columns(); i++) {
                String text = row.cell(i);
                if (text.isEmpty()) continue;
                int x = row.x(i);
                int color = row.color(i);
                //? if extracthud {
                /*graphics.text(font, text, x, y, color, false);
                *///?} else {
                graphics.drawString(font, text, x, y, color, false);
                //?}
            }
        }
        //? if matrixstack2d {
        /*graphics.pose().popMatrix();
        *///?} else {
        graphics.pose().popPose();
        //?}
    }
}
