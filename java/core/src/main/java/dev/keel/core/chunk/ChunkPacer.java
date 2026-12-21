package dev.keel.core.chunk;

import dev.keel.core.config.CongestionControl;

/** Per-player limits applied before vanilla removes chunks from its pending set. */
public final class ChunkPacer {
    static final long TICK_MICROS = 50_000;
    private static final int INITIAL_COST = 6 << 10;
    private static final int BBR_INITIAL_COST = 3 << 10;
    private static final int MIN_COST = 512;
    private static final int MAX_COST = 64 << 10;

    private final TerrainBudget budget;
    private double cost;
    private int lastTick;
    private long lastBytes;
    private int lastCount;

    public ChunkPacer(String congestion, TerrainPool pool) {
        budget = CongestionControl.fromName(congestion) == CongestionControl.BBR ? new TerrainBudget(pool) : null;
        // BBR has a separate byte cap during startup. Begin with a typical
        // spatially encoded chunk and adapt to the actual world.
        cost = budget == null ? INITIAL_COST : BBR_INITIAL_COST;
    }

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
        long used = 0;
        if (lastCount > 0 && tick - lastTick == 1 && wireBytes > lastBytes) {
            // Includes other traffic in the same tick. A busy tick should leave less room for terrain.
            used = wireBytes - lastBytes;
            double sample = (double) used / lastCount;
            cost += 0.25 * (Math.max(MIN_COST, Math.min(MAX_COST, sample)) - cost);
        }
        lastCount = 0;
        if (rttMicros <= 0 || window <= 0) {
            return Integer.MAX_VALUE;
        }
        long base = minRttMicros > 0 ? Math.min(minRttMicros, rttMicros) : rttMicros;
        int allowance = budget == null ? Integer.MAX_VALUE
                : budget.limit(tick, used, rttMicros, base, cost);
        // Two extra ticks cover client and server tick alignment without growing the queue with RTT.
        if (pendingAcks >= 2 + Math.ceil((double) base / TICK_MICROS)) {
            return 0;
        }
        double bytes = window * ((double) TICK_MICROS / rttMicros);
        return Math.min(allowance, Math.max(1, (int) Math.ceil(bytes / cost)));
    }
}
