package dev.keel.netty;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** One player list's remote sessions, including login traffic. Called on the server thread. */
public final class ServerTraffic {
    /** Read-only access from the local host's render thread. */
    public interface Source {
        Snapshot keel$hostTraffic();
    }

    private final Set<ConnectionMetrics> sessions = new HashSet<>();
    private final Totals closed = new Totals();
    private final TrafficWindow bandwidth = new TrafficWindow();
    private final TrafficWindow baseline = new TrafficWindow();

    public void joined(ConnectionMetrics metrics) {
        if (metrics != null && metrics.server()) sessions.add(metrics);
    }

    public Snapshot sample(long millis) {
        int online = 0;
        int optimized = 0;
        Totals totals = new Totals();
        for (Iterator<ConnectionMetrics> it = sessions.iterator(); it.hasNext();) {
            ConnectionMetrics metrics = it.next();
            if (metrics.isOpen()) {
                online++;
                if (metrics.optimized()) optimized++;
            } else if (!metrics.samplesPending()) {
                // The last zlib samples can finish after the channel closes.
                closed.add(metrics);
                it.remove();
                continue;
            }
            totals.add(metrics);
        }
        totals.rx += closed.rx;
        totals.tx += closed.tx;
        totals.vanillaRx += closed.vanillaRx;
        totals.vanillaTx += closed.vanillaTx;
        bandwidth.sample(millis, totals.rx + totals.tx);
        baseline.sample(millis, totals.vanillaRx + totals.vanillaTx);
        return new Snapshot(online, optimized, totals.rx, totals.tx, totals.vanillaRx, totals.vanillaTx,
                Math.round(bandwidth.rate()), Math.round(baseline.rate()));
    }

    private static final class Totals {
        long rx, tx, vanillaRx, vanillaTx;

        void add(ConnectionMetrics metrics) {
            long received = metrics.streamBytesReceived();
            long sent = metrics.streamBytesSent();
            rx += received;
            tx += sent;
            // Use the exact same readings on both sides for unmodified TCP sessions.
            vanillaRx += metrics.optimized() ? metrics.vanillaBytesReceived() : received;
            vanillaTx += metrics.optimized() ? metrics.vanillaBytesSent() : sent;
        }
    }

    /** Byte counters and combined bytes per second, from the server's perspective. */
    public static final class Snapshot {
        public final int online, optimized;
        public final long rx, tx, vanillaRx, vanillaTx, rate, vanillaRate;

        Snapshot(int online, int optimized, long rx, long tx, long vanillaRx, long vanillaTx,
                 long rate, long vanillaRate) {
            this.online = online;
            this.optimized = optimized;
            this.rx = rx;
            this.tx = tx;
            this.vanillaRx = vanillaRx;
            this.vanillaTx = vanillaTx;
            this.rate = rate;
            this.vanillaRate = vanillaRate;
        }
    }
}
