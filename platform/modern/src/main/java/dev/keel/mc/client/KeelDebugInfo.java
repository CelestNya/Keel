package dev.keel.mc.client;

import dev.keel.core.nativeio.QuicStats;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.PacketCounter;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkStats;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.resources.language.I18n;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Builds the Keel lines of the F3 screen. Render thread only. */
public final class KeelDebugInfo {
    private static final long SAMPLE_MILLIS = 1000;
    private static final List<String> cached = new ArrayList<>(4);

    private static WeakReference<ConnectionMetrics> sampled = new WeakReference<>(null);
    private static long sampleTime;
    private static long[] previous = new long[4];
    private static double[] rates = new double[4];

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
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        if (metrics != sampled.get() || now - sampleTime >= SAMPLE_MILLIS) {
            cached.clear();
            refresh(metrics, now);
        }
        for (int i = 0; i < cached.size(); i++) {
            lines.add(cached.get(i));
        }
    }

    private static void refresh(ConnectionMetrics metrics, long now) {
        QuicStats quic = metrics.quicStats();
        long[] current = {
                metrics.streamBytesReceived(),
                metrics.streamBytesSent(),
                quic == null ? 0 : quic.udpBytesReceived(),
                quic == null ? 0 : quic.udpBytesSent(),
        };
        long elapsed = now - sampleTime;
        if (metrics != sampled.get()) {
            sampled = new WeakReference<>(metrics);
            rates = new double[4];
        } else {
            for (int i = 0; i < current.length; i++) {
                rates[i] = Math.max(0, current[i] - previous[i]) * 1000.0 / elapsed;
            }
        }
        previous = current;
        sampleTime = now;
        long packetBytesReceived = 0;
        for (PacketCounter counter : metrics.packets()) {
            packetBytesReceived += counter.receivedBytes();
        }
        cached.add("");
        cached.add(I18n.get("keel.debug.stream", metrics.quic() == null ? metrics.transport() : "Keel QUIC", TrafficFormat.rate(rates[0]),
                TrafficFormat.rate(rates[1]), TrafficFormat.percent(current[0], packetBytesReceived))
                + (metrics.tracing() ? " | REC" : ""));
        if (quic != null) {
            String recovery = quic.recovering() ? I18n.get("keel.debug.recovering")
                    : quic.resumptions() == 0 ? "" : I18n.get("keel.debug.resumed", quic.resumptions());
            cached.add(I18n.get("keel.debug.path", String.format(Locale.ROOT, "%.1f", quic.rttMicros() / 1000.0),
                    String.format(Locale.ROOT, "%.1f", quic.minRttMicros() / 1000.0),
                    String.format(Locale.ROOT, "%.2f%%", quic.lossRate() * 100),
                    TrafficFormat.bytes(quic.congestionWindow()), quic.mtu()) + recovery);
            cached.add(I18n.get("keel.debug.udp", TrafficFormat.rate(rates[2]), TrafficFormat.rate(rates[3])));
        }
        ChunkStats chunks = metrics.chunkStats();
        if (chunks != null && chunks.packets() > 0) {
            long saved = chunks.savedBytes() - chunks.manifestBytes();
            cached.add(I18n.get("keel.debug.chunks", TrafficFormat.percent(chunks.hits(), chunks.blocks()),
                    chunks.persistentHits(), chunks.deltas(), TrafficFormat.bytes(chunks.retainedBytes())));
            cached.add(I18n.get("keel.debug.savings", TrafficFormat.bytes(chunks.manifestBytes()),
                    (saved < 0 ? "-" : "") + TrafficFormat.bytes(Math.abs(saved))));
            cached.add(I18n.get("keel.debug.decode", chunks.packets(),
                    String.format(Locale.ROOT, "%.2f", chunks.transformNanos() / 1e6 / chunks.packets()),
                    String.format(Locale.ROOT, "%.2f", chunks.peakTransformNanos() / 1e6)));
        }
    }
}
