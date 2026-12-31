package dev.keel.netty;

import dev.keel.core.nativeio.QuicStats;
import dev.keel.netty.chunk.ChunkStats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleFunction;
import java.util.function.ToIntFunction;

/** Client-side traffic comparison, independent of Minecraft's font and rendering APIs. */
public final class TrafficTable {
    public interface Labels {
        String get(String key, Object... args);
    }

    public static final int BACKGROUND = 0x90505050;
    public static final int LINE = 10;
    private static final int TEXT = 0xFFE0E0E0;
    private static final int MUTED = 0xFFCCCCCC;
    private static final int ACCENT = 0xFF55FF55;
    private static final int EXTRA = 0xFFFFAA00;

    public static final class Row {
        private final int color;
        private final String[] cells;
        private final int[] offsets;
        private int y, width;

        private Row(int color, String... cells) {
            this.color = color;
            this.cells = cells;
            offsets = new int[cells.length];
        }

        public int width() { return width; }
        public int y() { return y; }
        public int columns() { return cells.length; }
        public String cell(int i) { return cells[i]; }
        public int x(int i) { return 4 + offsets[i]; }
        public int color(int i) {
            return i == 3 || cells.length == 1 ? color : i == 1 ? MUTED : TEXT;
        }
    }

    private final List<Row> rows = new ArrayList<>(24);
    private final int[] right = new int[4];
    private int width, height;

    public void clear() { rows.clear(); }
    public int size() { return rows.size(); }
    public Row row(int i) { return rows.get(i); }
    public void message(String text) { rows.add(new Row(TEXT, text)); }

    public void layout(Labels labels, ConnectionMetrics metrics, QuicStats path,
                       TrafficWindow rx, TrafficWindow tx, TrafficWindow vanillaRx, TrafficWindow vanillaTx,
                       double udpRate, long udpBytes, TrafficWindow network, TrafficWindow vanillaNetwork) {
        String duration = TrafficFormat.duration(System.currentTimeMillis() - metrics.openedMillis());
        String transport = metrics.quic() != null ? "Keel (QUIC)" : metrics.transport();
        rows.add(new Row(0xFFFFFFFF, transport + "  " + labels.get("keel.traffic.session", duration)
                + (metrics.tracing() ? " | REC" : "")));
        if (path != null) {
            message(labels.get("keel.traffic.path", Math.round(path.rttMicros() / 1000.0),
                    TrafficFormat.percent(path.lostPackets(), path.sentPackets())));
        }
        boolean compare = metrics.optimized();
        streams(labels, compare, rx, tx, vanillaRx, vanillaTx);
        boolean quic = metrics.quic() != null;
        if (metrics.network() != null && (!quic || path != null)) {
            rows.add(new Row(MUTED, labels.get(quic ? "keel.traffic.udp" : "keel.traffic.tcp_payload",
                    TrafficFormat.rate(quic ? udpRate : rx.rate() + tx.rate()),
                    TrafficFormat.bytes(quic ? udpBytes : rx.bytes() + tx.bytes()))));
            network(labels, metrics.network().family(), metrics.transport(), compare, network, vanillaNetwork,
                    rx.rate() + tx.rate(), rx.bytes() + tx.bytes(),
                    vanillaRx.rate() + vanillaTx.rate(), vanillaRx.bytes() + vanillaTx.bytes());
        }
        if (compare) {
            ChunkStats chunks = metrics.chunkStats();
            if (chunks != null && chunks.blocks() > 0) {
                rows.add(new Row(MUTED, labels.get("keel.traffic.cache", TrafficFormat.percent(chunks.hits(), chunks.blocks()))));
            }
        }
    }

    void network(Labels labels, String family, String transport, boolean compare,
                 TrafficWindow current, TrafficWindow vanilla, double streamRate, long streamBytes,
                 double baselineRate, long baselineBytes) {
        String vanillaTcp = labels.get("keel.traffic.vanilla_tcp");
        rows.add(new Row(MUTED, labels.get("keel.traffic.network", family), compare ? vanillaTcp : "",
                compare ? transport : vanillaTcp, compare ? labels.get("keel.traffic.saved") : ""));
        add(labels, "overhead_rate", vanilla.rate() - baselineRate, current.rate() - streamRate,
                compare, TrafficFormat::rate);
        add(labels, "network_bandwidth", vanilla.rate(), current.rate(), compare, TrafficTable::mbps);
        add(labels, "overhead_total", vanilla.bytes() - baselineBytes, current.bytes() - streamBytes,
                compare, TrafficFormat::bytes);
        add(labels, "network_total", vanilla.bytes(), current.bytes(), compare, TrafficFormat::bytes);
        if (compare && vanilla.bytes() > 0 && vanilla.bytes() >= baselineBytes && current.bytes() >= streamBytes) {
            savings(labels, vanilla.bytes() - current.bytes(), "keel.traffic.total_saved", "keel.traffic.total_extra");
        }
    }

    void streams(Labels labels, boolean compare, TrafficWindow rx, TrafficWindow tx,
                 TrafficWindow vanillaRx, TrafficWindow vanillaTx) {
        header(labels, compare);
        add(labels, "download", vanillaRx.rate(), rx.rate(), compare, TrafficFormat::rate);
        add(labels, "upload", vanillaTx.rate(), tx.rate(), compare, TrafficFormat::rate);
        add(labels, "bandwidth", vanillaRx.rate() + vanillaTx.rate(), rx.rate() + tx.rate(), compare, TrafficTable::mbps);
        add(labels, "received", vanillaRx.bytes(), rx.bytes(), compare, TrafficFormat::bytes);
        add(labels, "sent", vanillaTx.bytes(), tx.bytes(), compare, TrafficFormat::bytes);
        long baseline = vanillaRx.bytes() + vanillaTx.bytes();
        long total = rx.bytes() + tx.bytes();
        add(labels, "total", baseline, total, compare, TrafficFormat::bytes);
        if (!compare) rows.add(new Row(MUTED, labels.get("keel.traffic.tcp")));
    }

    /** Append the operator section to the measured client session. */
    public void server(Labels labels, ServerTraffic.Snapshot stats) {
        rows.add(new Row(0xFFFFFFFF, labels.get("keel.traffic.server", stats.optimized, stats.online)));
        header(labels, true);
        add(labels, "bandwidth", stats.vanillaRate, stats.rate, true, TrafficTable::mbps);
        add(labels, "server_rx", stats.vanillaRx, stats.rx, true, TrafficFormat::bytes);
        add(labels, "server_tx", stats.vanillaTx, stats.tx, true, TrafficFormat::bytes);
        long baseline = stats.vanillaRx + stats.vanillaTx;
        long total = stats.rx + stats.tx;
        add(labels, "total", baseline, total, true, TrafficFormat::bytes);
        savings(labels, baseline - total, "keel.traffic.reduced", "keel.traffic.extra");
    }

    private static String mbps(double value) {
        return String.format(Locale.ROOT, "%.3f Mbps", value * 8 / 1_000_000);
    }

    private void header(Labels labels, boolean compare) {
        rows.add(new Row(MUTED, labels.get("keel.traffic.stream"), compare ? labels.get("keel.traffic.estimate") : "",
                labels.get("keel.traffic.actual"), compare ? labels.get("keel.traffic.saved") : ""));
    }

    private void savings(Labels labels, long delta, String saved, String extra) {
        rows.add(new Row(delta < 0 ? EXTRA : ACCENT,
                labels.get(delta < 0 ? extra : saved, TrafficFormat.bytes(Math.abs(delta)))));
    }

    private void add(Labels labels, String label, double estimate, double actual, boolean compare,
                     DoubleFunction<String> format) {
        // Stream writes may still be queued when the QUIC path is sampled.
        // A negative difference cannot identify the cost of protocol headers.
        String saving = !compare ? "" : estimate <= 0 || actual < 0 ? "-"
                : String.format(Locale.ROOT, "%.1f%%", (estimate - actual) * 100 / estimate);
        rows.add(new Row(actual == estimate || estimate <= 0 || actual < 0 ? TEXT : actual > estimate ? EXTRA : ACCENT,
                labels.get("keel.traffic." + label), !compare ? "" : estimate < 0 ? "-" : format.apply(estimate),
                actual < 0 ? "-" : format.apply(actual), saving));
    }

    /** Measure once per sample. The renderer only needs the cached coordinates and colors. */
    public void measure(ToIntFunction<String> font) {
        width = height = 0;
        Arrays.fill(right, 0);
        boolean table = false;
        for (Row row : rows) {
            if (table != (row.columns() > 1)) height += 3;
            table = row.columns() > 1;
            row.y = 3 + height;
            height += LINE;
            if (!table) {
                row.width = font.applyAsInt(row.cells[0]);
                width = Math.max(width, row.width);
            } else {
                for (int i = 0; i < row.columns(); i++) {
                    int cell = font.applyAsInt(row.cells[i]);
                    row.offsets[i] = i == 0 ? 0 : cell;
                    right[i] = Math.max(right[i], cell);
                }
            }
        }
        for (int i = 1; i < right.length; i++) right[i] += right[i - 1] + (right[i] == 0 ? 0 : 9);
        for (Row row : rows) {
            if (row.columns() == 1) continue;
            row.width = right[3];
            for (int i = 1; i < row.columns(); i++) row.offsets[i] = right[i] - row.offsets[i];
        }
        width = Math.max(width, right[3]);
    }

    public float scale(int guiWidth, int guiHeight) {
        if (width <= 0 || height <= 0 || guiWidth <= 8 || guiHeight <= 8) return 0;
        return Math.min(1f, Math.min((guiWidth - 8f) / width, (guiHeight - 8f) / height));
    }
}
