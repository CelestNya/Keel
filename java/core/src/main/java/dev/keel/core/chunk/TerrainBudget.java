package dev.keel.core.chunk;

/**
 * Per-player token bucket for BBR. Its probing window can grow even while
 * terrain queues ahead of play packets on the same ordered stream.
 */
final class TerrainBudget {
    // Bytes per game tick. Start with four typical spatially encoded chunks.
    private static final int INITIAL_RATE = 12 << 10;
    static final int CLEAR_START_RATE = 32 << 10;
    private static final int MIN_RATE = 2 << 10;
    static final int MAX_RATE = 512 << 10;
    private static final long GROW_BELOW_MICROS = 30_000;
    private static final long BACK_OFF_ABOVE_MICROS = 45_000;
    private static final long DECAY_MICROS_PER_TICK = 1_000;

    private final TerrainPool pool;
    private boolean initialized;
    private int lastTick;
    private double rate = INITIAL_RATE;
    private double credit;
    private int cooldown;
    private long peakRtt;
    private long jitterAllowance;

    TerrainBudget(TerrainPool pool) {
        this.pool = pool;
    }

    int limit(int tick, long used, long rttMicros, long baseMicros, double cost) {
        return limit(tick, used, rttMicros, baseMicros, cost, 0);
    }

    int limit(int tick, long used, long rttMicros, long baseMicros, double cost, long tickNanos) {
        long delay = rttMicros - baseMicros;
        if (!initialized) {
            // A short, unqueued login can carry a full vanilla batch. Never
            // grant this initial burst again after a stall or path change.
            if (baseMicros <= 60_000 && delay < 10_000) {
                rate = CLEAR_START_RATE;
            }
            peakRtt = rttMicros;
            initialized = true;
        } else if (tick - lastTick != 1) {
            // A gap can include recovery or a path change. Never bank idle ticks.
            rate = INITIAL_RATE;
            credit = 0;
            cooldown = 0;
            peakRtt = rttMicros;
            jitterAllowance = 0;
        } else {
            credit -= used;
            observeJitter(rttMicros, baseMicros);
            adjust(used, rttMicros, delay);
        }
        lastTick = tick;
        // Carry at most one chunk of credit or debt. Even a chunk larger than
        // the refill can eventually fit, without a catch-up burst after a stall.
        double refill = pool.share(tick, used, delay, rate, rttMicros, tickNanos);
        credit = Math.max(-cost, Math.min(cost, credit)) + refill;
        return Math.max(0, (int) (credit / cost));
    }

    private void observeJitter(long rttMicros, long baseMicros) {
        // The path minimum may be a jitter trough. Learn only from falls
        // below a recent peak, without adding repeated small fluctuations.
        long bound = Math.min(ChunkPacer.TICK_MICROS, baseMicros / 3);
        peakRtt = Math.max(rttMicros, Math.min(rttMicros + bound, peakRtt - DECAY_MICROS_PER_TICK));
        jitterAllowance = Math.min(bound, Math.max(peakRtt - rttMicros, jitterAllowance - DECAY_MICROS_PER_TICK));
    }

    private void adjust(long used, long rttMicros, long delayMicros) {
        long pressure = delayMicros - jitterAllowance;
        if (cooldown > 0) {
            cooldown--;
        } else if (pressure > BACK_OFF_ABOVE_MICROS) {
            rate = Math.max(MIN_RATE, rate * (pressure > 75_000 ? 0.75 : 0.90));
            // Give the smaller batch a round trip to affect the measurement.
            cooldown = (int) (rttMicros / ChunkPacer.TICK_MICROS);
        } else if (pressure < GROW_BELOW_MICROS && used >= rate * 0.7) {
            // Only the raw delay can authorize a fast probe.
            double gain = delayMicros < 10_000 ? 2.0 : delayMicros < 18_000 ? 1.1 : 1.035;
            rate = Math.min(MAX_RATE, rate * gain);
        }
    }
}
