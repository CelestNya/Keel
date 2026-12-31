package dev.keel.netty;

import dev.keel.core.nativeio.QuicStats;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** One client-side set of rolling samples. Never retain a disconnected channel. */
public final class TrafficMonitor {
    private final TrafficTable table = new TrafficTable();
    private WeakReference<ConnectionMetrics> session = new WeakReference<>(null);
    private TrafficWindow rx, tx, vanillaRx, vanillaTx, udpRx, udpTx;
    private TrafficWindow network, vanillaNetwork;
    private QuicStats path;
    private final List<String> details = new ArrayList<>(7);
    private long nextSample, nextPath, resumptions, restoredUntil;
    private boolean local, recovering;

    public TrafficTable table() { return table; }

    public boolean recovering() { return recovering; }
    public boolean notice(long now) { return recovering || now < restoredUntil; }

    /** The table, recovery banner and F3 can all request the same sample in one frame. */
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
            recovering = path != null && path.recovering();
            if (path == null || recovering) restoredUntil = 0;
            else if (path.resumptions() > resumptions) restoredUntil = now + 2000;
            if (path != null) resumptions = path.resumptions();
        }
        if (now < nextSample) return;
        nextSample = now + 1000;
        table.clear();
        details.clear();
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
        if (metrics != null) {
            table.layout(labels, metrics, path, rx, tx, vanillaRx, vanillaTx,
                    udpRx.rate() + udpTx.rate(), udpRx.bytes() + udpTx.bytes(), network, vanillaNetwork);
        } else if (server == null || !local) {
            table.message("Keel: " + labels.get(local ? "keel.traffic.local" : "keel.traffic.waiting"));
            return;
        }
        if (server != null) table.server(labels, server);
    }

    public void debug(List<String> lines, TrafficTable.Labels labels, ConnectionMetrics metrics) {
        if (metrics == null || metrics != session.get() || rx == null) return;
        if (details.isEmpty()) TrafficFormat.debug(details, labels, metrics, path, rx.bytes(), rx.rate(), tx.rate(), udpRx.rate(), udpTx.rate());
        for (int i = 0; i < details.size(); i++) lines.add(details.get(i));
    }
}
