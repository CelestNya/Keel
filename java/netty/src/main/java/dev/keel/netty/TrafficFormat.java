package dev.keel.netty;

import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.chunk.ChunkStats;

import java.util.List;
import java.util.Locale;

/** Compact human-readable formatting of traffic figures for logs, commands and overlays. */
public final class TrafficFormat {
    private TrafficFormat() {
    }

    /** Formats a byte count with binary units, e.g. {@code 12.3 KiB}. */
    public static String bytes(double bytes) {
        if (bytes < 1024) {
            return String.format(Locale.ROOT, "%.0f B", bytes);
        }
        String[] units = {"KiB", "MiB", "GiB", "TiB"};
        int unit = -1;
        while (bytes >= 1024 && unit < units.length - 1) {
            bytes /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, bytes < 10 ? "%.2f %s" : bytes < 100 ? "%.1f %s" : "%.0f %s",
                bytes, units[unit]);
    }

    /** Formats a byte rate, e.g. {@code 12.3 KiB/s}. */
    public static String rate(double bytesPerSecond) {
        return bytes(bytesPerSecond) + "/s";
    }

    /** Formats a ratio as a percentage, or {@code -} if the denominator is zero. */
    public static String percent(long part, long whole) {
        return whole == 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", 100.0 * part / whole);
    }

    /** Localized F3 statistics. Call once per sample while the debug screen is visible. */
    public static void debug(List<String> lines, TrafficTable.Labels labels, ConnectionMetrics metrics, QuicStats quic,
                             long received, double rx, double tx, double udpRx, double udpTx) {
        long packetBytes = 0;
        for (PacketCounter counter : metrics.packets()) packetBytes += counter.receivedBytes();
        lines.add("");
        lines.add(labels.get("keel.debug.stream", metrics.quic() == null ? metrics.transport() : "Keel QUIC",
                rate(rx), rate(tx), percent(received, packetBytes)) + (metrics.tracing() ? " | REC" : ""));
        if (quic != null) {
            String recovery = quic.recovering() ? labels.get("keel.debug.recovering")
                    : quic.resumptions() == 0 ? "" : labels.get("keel.debug.resumed", quic.resumptions());
            lines.add(labels.get("keel.debug.path", String.format(Locale.ROOT, "%.1f", quic.rttMicros() / 1000.0),
                    String.format(Locale.ROOT, "%.1f", quic.minRttMicros() / 1000.0),
                    String.format(Locale.ROOT, "%.2f%%", quic.lossRate() * 100), bytes(quic.congestionWindow()), quic.mtu()) + recovery);
            lines.add(labels.get("keel.debug.udp", rate(udpRx), rate(udpTx)));
        }
        ChunkStats chunks = metrics.chunkStats();
        if (chunks != null && chunks.packets() > 0) {
            long saved = chunks.savedBytes() - chunks.manifestBytes();
            lines.add(labels.get("keel.debug.chunks", percent(chunks.hits(), chunks.blocks()),
                    chunks.persistentHits(), chunks.deltas(), bytes(chunks.retainedBytes())));
            lines.add(labels.get("keel.debug.savings", bytes(chunks.manifestBytes()), (saved < 0 ? "-" : "") + bytes(Math.abs(saved))));
            lines.add(labels.get("keel.debug.decode", chunks.packets(),
                    String.format(Locale.ROOT, "%.2f", chunks.transformNanos() / 1e6 / chunks.packets()),
                    String.format(Locale.ROOT, "%.2f", chunks.peakTransformNanos() / 1e6)));
        }
    }

    /** Summarizes QUIC path statistics, e.g. {@code rtt 23.1 ms (min 20.0) loss 0.40% cwnd 120 KiB mtu 1452}. */
    public static String quic(QuicStats stats) {
        return String.format(Locale.ROOT, "rtt %.1f ms (min %.1f) loss %.2f%% cwnd %s mtu %d",
                stats.rttMicros() / 1000.0, stats.minRttMicros() / 1000.0, stats.lossRate() * 100,
                bytes(stats.congestionWindow()), stats.mtu())
                + (stats.recovering() ? " | recovering" : "")
                + (stats.resumptions() == 0 ? "" : " | resumed " + stats.resumptions());
    }

    /** These byte deltas precede zstd and do not estimate UDP traffic. */
    public static String chunks(ChunkStats stats) {
        long saved = stats.savedBytes() - stats.manifestBytes();
        String delta = saved < 0 ? bytes(-saved) + " overhead" : bytes(saved) + " saved";
        return "chunk cache " + percent(stats.hits(), stats.blocks()) + " hits, "
                + stats.persistentHits() + " disk, " + stats.deltas() + " deltas, " + stats.manifestBytes() + " B manifest, "
                + delta + " net before zstd, "
                + bytes(stats.retainedBytes()) + " held";
    }

    /** Formats a duration in milliseconds, e.g. {@code 1h02m} or {@code 45s}. */
    public static String duration(long millis) {
        long seconds = millis / 1000;
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return String.format(Locale.ROOT, "%dm%02ds", seconds / 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%dh%02dm", seconds / 3600, seconds / 60 % 60);
    }
}
