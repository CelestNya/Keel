package dev.keel.core.chunk;

/** Pace terrain without treating bytes admitted to a TCP socket as delivered bytes. */
public final class TcpChunkPacer {
    private static final long TICK = 50_000_000L;
    private final int pipeline;
    private final int burst;
    private long probe;
    private int window = 10;

    public TcpChunkPacer(long queryNanos, int targetMillis) {
        // Keep enough batches in flight for the unloaded login round trip.
        pipeline = (int) Math.max(1, Math.min(10, 1 + queryNanos / TICK));
        // A soft serialization estimate, not a TCP throughput measurement. About
        // 2 KiB per chunk over a 2 Mbit/s constrained path costs 8 ms.
        burst = (targetMillis + 7) / 8;
    }

    public void sent(long now, int pending) {
        if (pending == 0) probe = now;
    }

    public void acknowledged(long now) {
        if (probe == 0) return;
        // A queued batch must never inflate the window.
        window = (int) Math.max(3, Math.min(10, 1 + (now - probe) / TICK));
        probe = 0;
    }

    public int limit(int pending, boolean interacting) {
        if (pending >= window) return 0;
        if (!interacting || pending < pipeline) return Integer.MAX_VALUE;
        // Keep one extra chunk for tick alignment, then drain after two short batches.
        if (pending == pipeline) return burst + 1;
        return pending == pipeline + 1 ? burst : 0;
    }
}
