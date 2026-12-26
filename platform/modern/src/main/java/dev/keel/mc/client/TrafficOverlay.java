package dev.keel.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.TrafficWindow;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
//? if >=26.3 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;
*///?} else {
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.Util;
//?}
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleFunction;

/** A client-only stream comparison. UDP includes transport overhead and stays separate. */
public final class TrafficOverlay {
    public static final KeyMapping TOGGLE = new KeyMapping("key.keel.traffic", InputConstants.KEY_K,
            //? if >=26.3 {
            /*KeyMapping.Category.DEBUG);
            *///?} else {
            KeyMapping.CATEGORY_MISC);
            //?}

    public static final KeyMapping DIRECT = new KeyMapping("key.keel.direct", InputConstants.KEY_BACKSLASH,
            //? if >=26.3 {
            /*KeyMapping.Category.MISC);
            *///?} else {
            KeyMapping.CATEGORY_MISC);
            //?}

    private static final int TEXT = 0xFFE0E0E0;
    private static final int MUTED = 0xFFCCCCCC;
    private static final int ACCENT = 0xFF55FF55;
    private static final int EXTRA = 0xFFFFAA00;
    private static final int BACKGROUND = 0x90505050;
    private static final int LINE = 10;
    private record Row(int color, String[] cells, int[] offsets) {
        Row(int color, String... cells) {
            this(color, cells, new int[cells.length]);
        }
    }

    private WeakReference<ConnectionMetrics> session = new WeakReference<>(null);
    private final List<Row> rows = new ArrayList<>();
    private final int[] right = new int[4];
    private TrafficWindow rx, tx, vanillaRx, vanillaTx, udp;
    private static boolean visible;
    private boolean directDown;
    private Language language;
    private long nextSample;
    private int width;

    public static void toggle() {
        visible = !visible;
    }

    //? if >=26.3 {
    /*public void render(GuiGraphicsExtractor graphics) {
        Minecraft game = Minecraft.getInstance();
        boolean hidden = game.gui.hud.isHidden() || game.gui.screen() != null;
    *///?} else {
    public void render(GuiGraphics graphics) {
        Minecraft game = Minecraft.getInstance();
        boolean hidden = game.options.hideGui || game.screen != null;
    //?}
        // The direct binding is independent of debug-key dispatch.
        boolean click = false;
        while (DIRECT.consumeClick()) click = true;
        if (click && !directDown && !hidden) toggle();
        directDown = DIRECT.isDown();
        var listener = game.getConnection();
        if (listener == null) return;
        var connection = listener.getConnection();
        var metrics = ConnectionMetrics.of(((ConnectionAccessor) connection).keel$channel());
        long now = Util.getMillis();
        if (session.get() != metrics || language != Language.getInstance()) {
            language = Language.getInstance();
            session = new WeakReference<>(metrics);
            rx = new TrafficWindow();
            tx = new TrafficWindow();
            vanillaRx = new TrafficWindow();
            vanillaTx = new TrafficWindow();
            udp = new TrafficWindow();
            nextSample = now;
        }
        if (now >= nextSample) {
            nextSample = now + 1000;
            if (metrics != null) {
                rx.sample(now, metrics.streamBytesReceived());
                tx.sample(now, metrics.streamBytesSent());
                vanillaRx.sample(now, metrics.vanillaBytesReceived());
                vanillaTx.sample(now, metrics.vanillaBytesSent());
                var quic = metrics.quicStats();
                if (quic != null) udp.sample(now, quic.udpBytesReceived() + quic.udpBytesSent());
            }
            rows.clear();
        }
        if (hidden || !visible) return;
        Font font = game.font;
        if (rows.isEmpty()) {
            if (metrics == null) {
                rows.add(new Row(TEXT, "Keel: " + I18n.get(connection.isMemoryConnection()
                        ? "keel.traffic.local" : "keel.traffic.waiting")));
            } else {
                layout(metrics);
            }
            measure(font);
        }
        int height = rows.size() * LINE + 6;
        float scale = Math.min(1f, Math.min((graphics.guiWidth() - 8f) / width,
                (graphics.guiHeight() - 8f) / height));
        if (scale <= 0) return;
        //? if >=26.3 {
        /*graphics.nextStratum();
        graphics.pose().pushMatrix().scale(scale, scale);
        *///?} else {
        graphics.pose().pushPose();
        graphics.pose().scale(scale, scale, 1);
        //?}
        int y = 3;
        boolean table = false;
        for (Row row : rows) {
            if (table != (row.cells.length > 1)) y += 3;
            table = row.cells.length > 1;
            graphics.fill(2, y - 1, 6 + (table ? right[3] : row.offsets[0]), y + LINE - 1, BACKGROUND);
            for (int i = 0; i < row.cells.length; i++) {
                String text = row.cells[i];
                if (text.isEmpty()) continue;
                int x = i == 0 ? 4 : 4 + row.offsets[i];
                int color = i == 3 || !table ? row.color : i == 1 ? MUTED : TEXT;
                //? if >=26.3 {
                /*graphics.text(font, text, x, y, color, false);
                *///?} else {
                graphics.drawString(font, text, x, y, color, false);
                //?}
            }
            y += LINE;
        }
        //? if >=26.3 {
        /*graphics.pose().popMatrix();
        *///?} else {
        graphics.pose().popPose();
        //?}
    }

    private void layout(ConnectionMetrics metrics) {
        boolean compare = metrics.optimized();
        String duration = TrafficFormat.duration(System.currentTimeMillis() - metrics.openedMillis());
        rows.add(new Row(0xFFFFFFFF, (metrics.quic() != null ? "Keel (QUIC)" : metrics.transport())
                + "  " + I18n.get("keel.traffic.session", duration)));
        var path = metrics.quicStats();
        if (path != null) {
            rows.add(new Row(TEXT, I18n.get("keel.traffic.path", Math.round(path.rttMicros() / 1000.0),
                    TrafficFormat.percent(path.lostPackets(), path.sentPackets()))));
        }
        rows.add(new Row(MUTED, I18n.get("keel.traffic.stream"), compare ? I18n.get("keel.traffic.estimate") : "",
                I18n.get("keel.traffic.actual"), compare ? I18n.get("keel.traffic.saved") : ""));
        add("download", vanillaRx.rate(), rx.rate(), compare, TrafficFormat::rate);
        add("upload", vanillaTx.rate(), tx.rate(), compare, TrafficFormat::rate);
        add("bandwidth", vanillaRx.rate() + vanillaTx.rate(), rx.rate() + tx.rate(), compare,
                value -> String.format(Locale.ROOT, "%.3f Mbps", value * 8 / 1_000_000));
        add("received", vanillaRx.bytes(), rx.bytes(), compare, TrafficFormat::bytes);
        add("sent", vanillaTx.bytes(), tx.bytes(), compare, TrafficFormat::bytes);
        long baseline = vanillaRx.bytes() + vanillaTx.bytes();
        long total = rx.bytes() + tx.bytes();
        add("total", baseline, total, compare, TrafficFormat::bytes);
        if (compare) {
            long delta = baseline - total;
            rows.add(new Row(delta < 0 ? EXTRA : ACCENT, I18n.get(delta < 0 ? "keel.traffic.extra" : "keel.traffic.reduced",
                    TrafficFormat.bytes(Math.abs(delta)))));
            if (path != null) {
                rows.add(new Row(MUTED, I18n.get("keel.traffic.udp", TrafficFormat.rate(udp.rate()), TrafficFormat.bytes(udp.bytes()))));
            }
            var chunks = metrics.chunkStats();
            if (chunks != null && chunks.blocks() > 0) {
                rows.add(new Row(MUTED, I18n.get("keel.traffic.cache", TrafficFormat.percent(chunks.hits(), chunks.blocks()))));
            }
        } else {
            rows.add(new Row(MUTED, I18n.get("keel.traffic.tcp")));
        }
    }

    private void measure(Font font) {
        width = 0;
        Arrays.fill(right, 0);
        for (Row row : rows) {
            if (row.cells.length == 1) {
                row.offsets[0] = font.width(row.cells[0]);
                width = Math.max(width, row.offsets[0]);
            } else {
                for (int i = 0; i < row.cells.length; i++) {
                    row.offsets[i] = font.width(row.cells[i]);
                    right[i] = Math.max(right[i], row.offsets[i]);
                }
            }
        }
        for (int i = 1; i < right.length; i++) right[i] += right[i - 1] + (right[i] == 0 ? 0 : 9);
        for (Row row : rows) {
            for (int i = 1; i < row.cells.length; i++) {
                row.offsets[i] = right[i] - row.offsets[i];
            }
        }
        width = Math.max(width, right[3]);
    }

    private void add(String label, double estimate, double actual, boolean compare,
                     DoubleFunction<String> format) {
        String saving = !compare ? "" : estimate == 0 ? "-"
                : String.format(Locale.ROOT, "%.1f%%", (estimate - actual) * 100 / estimate);
        rows.add(new Row(actual == estimate || estimate == 0 ? TEXT : actual > estimate ? EXTRA : ACCENT,
                I18n.get("keel.traffic." + label),
                compare ? format.apply(estimate) : "", format.apply(actual), saving));
    }
}
