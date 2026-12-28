package dev.keel.mc.client;

import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
//? if utilpackage {
/*import net.minecraft.util.Util;
*///?} else {
import net.minecraft.Util;
//?}
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.util.List;

/** Builds the Keel lines of the F3 screen. Render thread only. */
public final class KeelDebugInfo {
    private KeelDebugInfo() {
    }

    /** Appends the current connection's statistics, if it is a measured remote connection. */
    public static void append(List<String> lines) {
        ClientPacketListener listener = Minecraft.getInstance().getConnection();
        if (listener == null) {
            return;
        }
        ConnectionMetrics metrics = ConnectionMetrics.of(((ConnectionAccessor) listener.getConnection()).keel$channel());
        if (metrics == null) {
            return;
        }
        TrafficOverlay.MONITOR.sample(metrics, false, Util.getMillis());
        TrafficOverlay.MONITOR.debug(lines, TrafficOverlay::label, metrics);
    }
}
