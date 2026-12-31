package dev.keel.netty;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Command state shared by the TCP and QUIC listeners of one game server. */
public final class ServerMetrics {
    private static final AttributeKey<ServerMetrics> KEY = NettyTransport.key("keel:server_metrics");
    private final Set<ConnectionMetrics> live = new HashSet<>();
    private final Map<String, long[]> closed = new TreeMap<>();
    private ConnectionMetrics.TraceSettings trace = ConnectionMetrics.autoTrace();

    /** Attach before binding so even the first accepted socket inherits this server. */
    public void attach(ServerBootstrap tcp) {
        tcp.childAttr(KEY, this);
    }

    void attach(Channel channel) {
        channel.attr(KEY).set(this);
    }

    static ServerMetrics of(Channel channel) {
        return channel.attr(KEY).get();
    }

    synchronized ConnectionMetrics.TraceSettings opened(ConnectionMetrics metrics) {
        live.add(metrics);
        return trace;
    }

    synchronized void closed(ConnectionMetrics metrics) {
        if (live.remove(metrics)) metrics.addTo(closed);
    }

    public synchronized boolean recordingNewConnections() {
        return trace != null;
    }

    public synchronized int recordingCount() {
        int count = 0;
        for (ConnectionMetrics metrics : live) if (metrics.tracing()) count++;
        return count;
    }

    /** Called on the server thread. Never open or close files under the registry lock. */
    public int setTrace(ConnectionMetrics.TraceSettings settings) {
        List<ConnectionMetrics> connections;
        synchronized (this) {
            trace = settings;
            connections = new ArrayList<>(live);
        }
        for (ConnectionMetrics metrics : connections) {
            if (settings == null) metrics.stopTrace();
            else metrics.startTrace(settings);
        }
        return connections.size();
    }

    /** A closing connection contributes exactly once across the live and closed sets. */
    public synchronized Map<String, long[]> packets() {
        Map<String, long[]> totals = new TreeMap<>();
        closed.forEach((type, counts) -> totals.put(type, counts.clone()));
        for (ConnectionMetrics metrics : live) metrics.addTo(totals);
        return totals;
    }
}
