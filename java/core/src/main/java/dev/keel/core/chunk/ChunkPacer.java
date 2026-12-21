package dev.keel.core.chunk;

/** Per-player limits applied before vanilla removes chunks from its pending set. */
public final class ChunkPacer {
    private static final long TICK_MICROS = 50_000;
    private static final int INITIAL_COST = 6 << 10;
    private static final int MIN_COST = 512;
    private static final int MAX_COST = 64 << 10;

    private double cost = INITIAL_COST;
    private int lastTick;
    private long lastBytes;
    private int lastCount;

    /** Remember the stream cursor before the batch enters the asynchronous packet encoder. */
    public void sent(int tick, long wireBytes, int count) {
        lastTick = tick;
        lastBytes = wireBytes;
        lastCount = count;
    }

    /**
     * Estimate one tick's share of the congestion window. The game acknowledges
     * whole batches, so also bound the number in flight using the unloaded RTT.
     * Zero defers this tick. A positive limit can only reduce the vanilla quota.
     */
    public int limit(int tick, long wireBytes, long rttMicros, long minRttMicros, long window, int pendingAcks) {
        if (lastCount > 0 && tick - lastTick == 1 && wireBytes > lastBytes) {
            // Includes other traffic in the same tick. A busy tick should leave less room for terrain.
            double sample = (double) (wireBytes - lastBytes) / lastCount;
            cost += 0.25 * (Math.max(MIN_COST, Math.min(MAX_COST, sample)) - cost);
        }
        lastCount = 0;
        if (rttMicros <= 0 || window <= 0) {
            return Integer.MAX_VALUE;
        }
        long base = minRttMicros > 0 ? Math.min(minRttMicros, rttMicros) : rttMicros;
        // Two extra ticks cover client and server tick alignment without growing the queue with RTT.
        if (pendingAcks >= 2 + Math.ceil((double) base / TICK_MICROS)) {
            return 0;
        }
        double bytes = window * ((double) TICK_MICROS / rttMicros);
        return Math.max(1, (int) Math.ceil(bytes / cost));
    }
}
