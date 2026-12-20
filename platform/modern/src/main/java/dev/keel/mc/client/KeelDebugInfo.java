package dev.keel.mc.client;

import dev.keel.core.nativeio.QuicStats;
import dev.keel.mc.mixin.ConnectionAccessor;
import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.PacketCounter;
import dev.keel.netty.TrafficFormat;
import dev.keel.netty.chunk.ChunkStats;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.lang.ref.WeakReference;
import java.util.List;

/** Builds the Keel lines of the F3 screen. Render thread only. */
public final class KeelDebugInfo {
    private static final long SAMPLE_MILLIS = 1000;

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
        QuicStats quic = metrics.quicStats();
        sample(metrics, quic);

        long packetBytesReceived = 0;
        for (PacketCounter counter : metrics.packets()) {
            packetBytesReceived += counter.receivedBytes();
        }
        lines.add("");
        lines.add("Keel " + metrics.transport() + ": rx " + TrafficFormat.rate(rates[0])
                + " tx " + TrafficFormat.rate(rates[1])
                + " | rx stream ratio " + TrafficFormat.percent(metrics.streamBytesReceived(), packetBytesReceived)
                + (metrics.tracing() ? " | REC" : ""));
        if (quic != null) {
            lines.add("QUIC " + TrafficFormat.quic(quic) + " | udp rx " + TrafficFormat.rate(rates[2])
                    + " tx " + TrafficFormat.rate(rates[3]));
        }
        ChunkStats chunks = metrics.chunkStats();
        if (chunks != null && chunks.packets() > 0) {
            lines.add("Keel " + TrafficFormat.chunks(chunks));
        }
    }

    private static void sample(ConnectionMetrics metrics, QuicStats quic) {
        long now = System.currentTimeMillis();
        long[] current = {
                metrics.streamBytesReceived(),
                metrics.streamBytesSent(),
                quic == null ? 0 : quic.udpBytesReceived(),
                quic == null ? 0 : quic.udpBytesSent(),
        };
        if (metrics != sampled.get()) {
            sampled = new WeakReference<>(metrics);
            sampleTime = now;
            previous = current;
            rates = new double[4];
            return;
        }
        long elapsed = now - sampleTime;
        if (elapsed >= SAMPLE_MILLIS) {
            for (int i = 0; i < current.length; i++) {
                rates[i] = (current[i] - previous[i]) * 1000.0 / elapsed;
            }
            previous = current;
            sampleTime = now;
        }
    }
}
