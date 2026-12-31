package dev.keel.netty;

import dev.keel.core.nativeio.QuicStats;

import java.lang.ref.WeakReference;

/** One client-side set of rolling samples. Never retain a disconnected channel. */
public final class TrafficMonitor {
    public enum Mode { OFF, COMPACT, DETAILED }

    private Mode mode;
    private final TrafficTable table = new TrafficTable();
    private WeakReference<ConnectionMetrics> session = new WeakReference<>(null);
    private TrafficWindow rx, tx, vanillaRx, vanillaTx, udpRx, udpTx;
    private TrafficWindow network, vanillaNetwork;
    private QuicStats path;
    private long nextSample, nextPath, resumptions, restoredUntil;
    private boolean local, recovering;

    public TrafficMonitor() { this(Mode.OFF); }

    public TrafficMonitor(Mode mode) { this.mode = mode; }

    public Mode mode() { return mode; }

    /** Only invalidate the layout. Rates and totals span all three modes. */
    public void cycleMode() {
        switch (mode) {
            case OFF: mode = Mode.COMPACT; break;
            case COMPACT: mode = Mode.DETAILED; break;
            case DETAILED: mode = Mode.OFF; break;
        }
        table.clear();
    }

    public TrafficTable table() { return table; }

    public boolean recovering() { return recovering; }
    public boolean notice(long now) { return recovering || now < restoredUntil; }

    /** Keep traffic samples and recovery notices current even while the table is hidden. */
    public void sample(ConnectionMetrics metrics, boolean isLocal, long now) {
        if (session.get() != metrics || local != isLocal || (metrics == null && rx != null)) {
            session = new WeakReference<>(metrics);
            local = isLocal;
            path = null;
            rx = tx = vanillaRx = vanillaTx = udpRx = udpTx = null;
            network = vanillaNetwork = null;
            nextSample = nextPath = Long.MIN_VALUE;
            resumptions = restoredUntil = 0;
            recovering = false;
        }
        if (metrics != null && (now >= nextPath || now >= nextSample)) {
            nextPath = now + 250;
            path = metrics.quicStats();
            TcpStatus tcp = metrics.tcpStatus();
            recovering = path != null ? path.recovering() : tcp != null && tcp.recovering();
            long count = path != null ? path.resumptions() : tcp != null ? tcp.resumptions() : 0;
            if (recovering) restoredUntil = 0;
            else if (count > resumptions) restoredUntil = now + 2000;
            resumptions = count;
        }
        if (now < nextSample) return;
        nextSample = now + 1000;
        table.clear();
        if (metrics == null) return;
        if (rx == null) {
            rx = new TrafficWindow(); tx = new TrafficWindow();
            vanillaRx = new TrafficWindow(); vanillaTx = new TrafficWindow();
            udpRx = new TrafficWindow(); udpTx = new TrafficWindow();
            network = new TrafficWindow(); vanillaNetwork = new TrafficWindow();
        }
        rx.sample(now, metrics.streamBytesReceived());
        tx.sample(now, metrics.streamBytesSent());
        vanillaRx.sample(now, metrics.vanillaBytesReceived());
        vanillaTx.sample(now, metrics.vanillaBytesSent());
        if (path != null) {
            udpRx.sample(now, path.udpBytesReceived());
            udpTx.sample(now, path.udpBytesSent());
        }
        NetworkTraffic model = metrics.network();
        if (model == null) return;
        if (metrics.quic() == null) {
            network.sample(now, model.tcpBytes(rx.bytes(), tx.bytes()));
        } else if (path != null) {
            network.sample(now, model.quicBytes(udpRx.bytes() + udpTx.bytes(), path.udpDatagrams()));
        }
        vanillaNetwork.sample(now, metrics.optimized()
                ? model.vanillaBytes(vanillaRx.bytes(), vanillaTx.bytes()) : network.bytes());
    }

    public void layout(TrafficTable.Labels labels, ConnectionMetrics metrics) {
        layout(labels, metrics, null);
    }

    public void layout(TrafficTable.Labels labels, ConnectionMetrics metrics, ServerTraffic.Snapshot server) {
        table.clear();
        if (mode == Mode.OFF) return;
        if (metrics != null) {
            table.layout(labels, metrics, path, rx, tx, vanillaRx, vanillaTx,
                    udpRx.rate() + udpTx.rate(), udpRx.bytes() + udpTx.bytes(), network, vanillaNetwork,
                    mode == Mode.COMPACT);
            if (mode == Mode.COMPACT) return;
        } else if (server == null || !local) {
            table.message("Keel: " + labels.get(local ? "keel.traffic.local" : "keel.traffic.waiting"));
            return;
        }
        if (server != null) table.server(labels, server, mode == Mode.COMPACT);
    }
}
