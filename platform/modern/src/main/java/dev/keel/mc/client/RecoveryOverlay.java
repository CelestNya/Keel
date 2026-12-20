package dev.keel.mc.client;

import dev.keel.core.nativeio.QuicStats;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

import java.lang.ref.WeakReference;

/** Render-thread state scoped to one play session. Never replaces vanilla action bar messages. */
public final class RecoveryOverlay {
    private static final Component RETRYING = Component.translatable("keel.recovery.retrying");
    private static final Component RESTORED = Component.translatable("keel.recovery.restored");

    private WeakReference<ClientPacketListener> session = new WeakReference<>(null);
    private long nextSample;
    private long restoredUntil;
    private long resumptions;
    private boolean recovering;

    public void render(GuiGraphics graphics) {
        Minecraft game = Minecraft.getInstance();
        ClientPacketListener listener = game.getConnection();
        if (listener == null || game.options.hideGui) {
            return;
        }
        long now = Util.getMillis();
        if (listener != session.get()) {
            session = new WeakReference<>(listener);
            nextSample = restoredUntil = resumptions = 0;
            recovering = false;
        }
        if (now >= nextSample) {
            nextSample = now + 250;
            ConnectionMetrics metrics = ConnectionMetrics.of(((ConnectionAccessor) listener.getConnection()).keel$channel());
            QuicStats stats = metrics == null ? null : metrics.quicStats();
            recovering = stats != null && stats.recovering();
            if (stats == null || recovering) {
                restoredUntil = 0;
            } else if (stats.resumptions() > resumptions) {
                restoredUntil = now + 2000;
            }
            if (stats != null) {
                resumptions = stats.resumptions();
            }
        }
        if (!recovering && now >= restoredUntil) {
            return;
        }
        Component text = recovering ? RETRYING : RESTORED;
        int center = graphics.guiWidth() / 2;
        int halfWidth = game.font.width(text) / 2 + 6;
        int top = graphics.guiHeight() - 87;
        graphics.fill(center - halfWidth, top, center + halfWidth, top + 15, 0xB0000000);
        graphics.drawCenteredString(game.font, text, center, top + 3, recovering ? 0xFFCC66 : 0x80E6AC);
    }
}
