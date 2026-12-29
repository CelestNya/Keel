package dev.keel.core.chunk;

/** Ordered vanilla batch ACKs include client processing, network and server tick alignment. */
public final class BatchFeedback {
    private static final long ACK_MARGIN_MICROS = 100_000;
    private static final long HALF_TICK_MICROS = ChunkPacer.TICK_MICROS / 2;
    private static final int HEAVY_PRESSURE = 6;
    private final long[] starts = new long[16];
    private int read;
    private int pending;
    private int lastTick;
    private int busyTicks;
    private long minAckMicros = Long.MAX_VALUE;
    private int steadyAcks;
    private volatile long ackMicros;
    private volatile long peakMicros;
    private volatile long batches;
    private volatile long throttled;
    private volatile int backlog;
    private volatile float demand;
    private final long[] positions = new long[256];
    private final long[] stamps = new long[256];
    private final byte[] phases = new byte[256];
    private volatile long readySamples, readyTotal, readyPeak;
    private volatile long queueSamples, queueTotal, queuePeak;

    private static int slot(long pos) {
        int key = (int) pos ^ (int) (pos >>> 32) * 31;
        return (key * 0x9e3779b9) >>> 24;
    }

    /** Bounded samples only: collisions discard an observation, never delay a send. */
    public void requested(long pos, long now) {
        int index = slot(pos);
        positions[index] = pos;
        stamps[index] = now;
        phases[index] = 1;
    }

    public void ready(long pos, long now) {
        int index = slot(pos);
        if (positions[index] == pos && phases[index] == 1) {
            long elapsed = now - stamps[index];
            readyTotal += elapsed;
            readyPeak = Math.max(readyPeak, elapsed);
            readySamples++;
        }
        positions[index] = pos;
        stamps[index] = now;
        phases[index] = 2;
    }

    public void selected(long pos, long now) {
        int index = slot(pos);
        if (positions[index] != pos || phases[index] != 2) return;
        phases[index] = 0;
        long elapsed = now - stamps[index];
        queueTotal += elapsed;
        queuePeak = Math.max(queuePeak, elapsed);
        queueSamples++;
    }

    public long readySamples() { return readySamples; }
    public long readyMean() { return readyTotal / Math.max(1, readySamples); }
    public long readyPeak() { return readyPeak; }
    public long queueSamples() { return queueSamples; }
    public long queueMean() { return queueTotal / Math.max(1, queueSamples); }
    public long queuePeak() { return queuePeak; }

    public void sent(long now) {
        if (pending == starts.length) {
            read++;
            pending--;
        }
        starts[(read + pending++) & 15] = now;
        batches++;
    }

    public void acknowledged(long now, float requested) {
        if (pending == 0) return;
        long sample = (now - starts[read++ & 15]) / 1000;
        pending--;
        if (sample <= 0) return;
        if (Float.isFinite(requested) && requested > 0) demand = Math.min(64, requested);
        peakMicros = Math.max(peakMicros, sample);
        minAckMicros = Math.min(minAckMicros, sample);
        steadyAcks = sample <= minAckMicros + HALF_TICK_MICROS ? Math.min(3, steadyAcks + 1) : 0;
        sample = Math.min(500_000, sample);
        ackMicros = ackMicros == 0 ? sample : (3 * ackMicros + sample) / 4;
    }

    /** React only to sustained pressure. Never grow the network or vanilla quota. */
    public int limit(int tick, int limit, int waiting, long tickNanos, long baseMicros, boolean interacting) {
        return applyLimit(tick, limit, waiting, tickNanos, baseMicros + ACK_MARGIN_MICROS, interacting);
    }

    /** Use the unloaded TCP login exchange as an RTT estimate. */
    public int limitTcp(int tick, int limit, int waiting, long tickNanos, long queryNanos, boolean interacting) {
        if (queryNanos <= 0) return limit(tick, limit, waiting, tickNanos, 0, interacting);
        // Leave headroom below the 500 ms sample ceiling even if login stalled.
        long baseMicros = Math.min(350_000, queryNanos / 1000);
        if (interacting) {
            // The ACK includes tick alignment. Only relax the two-chunk cap when
            // both the login and actual batch timings support a distant path.
            long threshold = ACK_MARGIN_MICROS;
            if (steadyAcks == 3 && baseMicros >= ACK_MARGIN_MICROS + HALF_TICK_MICROS
                    && minAckMicros >= ACK_MARGIN_MICROS + HALF_TICK_MICROS) {
                threshold = Math.min(baseMicros + ChunkPacer.TICK_MICROS, minAckMicros + HALF_TICK_MICROS);
                // Probe with one extra chunk, even on a high-latency narrow link.
                if (pending > 0) limit = Math.min(limit, 3);
            }
            return applyLimit(tick, limit, waiting, tickNanos, threshold, true);
        }
        // Once the four-chunk cap is active, let the queue drain before opening it again.
        boolean draining = tick - lastTick == 1 && busyTicks >= HEAVY_PRESSURE;
        long threshold = Math.max(ACK_MARGIN_MICROS, baseMicros + (draining ? 20_000 : ACK_MARGIN_MICROS));
        return applyLimit(tick, limit, waiting, tickNanos, threshold, false);
    }

    private int applyLimit(int tick, int limit, int waiting, long tickNanos, long threshold, boolean interacting) {
        backlog = waiting;
        if (tick - lastTick != 1) busyTicks = 0;
        lastTick = tick;
        boolean stressed = pending > 0 && ackMicros > threshold;
        if (tickNanos >= 45_000_000 || stressed) busyTicks = Math.min(8, busyTicks + 1);
        else busyTicks = Math.max(0, busyTicks - 2);
        int cap = limit;
        if (busyTicks >= 3) {
            int safe = demand > 0 ? Math.max(2, (int) Math.ceil(demand * 0.75)) : 6;
            cap = Math.min(cap, Math.min(safe, busyTicks >= HEAVY_PRESSURE ? 4 : 8));
        }
        if (interacting && (stressed || busyTicks >= 3)) cap = Math.min(cap, 2);
        if (cap < limit || cap == 0) throttled++;
        return cap;
    }

    public void idle() {
        backlog = 0;
        steadyAcks = 0;
    }
    public boolean allowExpensiveCompression() { return busyTicks < 3; }
    public long ackMicros() { return ackMicros; }
    public long peakMicros() { return peakMicros; }
    public long batches() { return batches; }
    public long throttled() { return throttled; }
    public int backlog() { return backlog; }
    public float demand() { return demand; }
}
