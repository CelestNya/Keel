package dev.keel.core.chunk;

/** Server tick position samples work for client-driven flight even when entity velocity is stale. */
public final class ChunkMotion {
    private static final double MAX_BLOCKS_PER_TICK = 12.0;
    private static final double MIN_SPEED = 0.55;
    private static final double MAX_LEAD = 5.0;

    private boolean initialized;
    private int lastTick;
    private double lastX;
    private double lastZ;
    private double vx;
    private double vz;

    public void sample(int tick, double x, double z) {
        int elapsed = tick - lastTick;
        if (initialized && elapsed == 0) {
            return;
        }
        double dx = x - lastX;
        double dz = z - lastZ;
        lastX = x;
        lastZ = z;
        lastTick = tick;
        double limit = MAX_BLOCKS_PER_TICK * elapsed;
        if (!initialized || elapsed < 1 || elapsed > 4 || dx * dx + dz * dz > limit * limit) {
            initialized = true;
            vx = vz = 0;
            return;
        }
        // Discard the old heading on sharp turns. Otherwise absorb packet jitter.
        double weight = dx * vx + dz * vz < 0 ? 1.0 : 0.5;
        vx += (dx / elapsed - vx) * weight;
        vz += (dz / elapsed - vz) * weight;
    }

    public ChunkPriority priority(int centerX, int centerZ, double lookX, double lookZ, long rttMicros) {
        double speed = Math.sqrt(vx * vx + vz * vz);
        if (speed <= MIN_SPEED) {
            return new ChunkPriority(centerX, centerZ, lookX, lookZ);
        }
        // Look ahead by a short render/loading allowance plus up to eight ticks of RTT.
        double ticks = 12 + Math.min(8, Math.max(0, rttMicros) / 50_000.0);
        double lead = Math.min(MAX_LEAD, (speed - MIN_SPEED) * ticks / 16);
        return new ChunkPriority(centerX, centerZ, lookX, lookZ, vx / speed, vz / speed, lead);
    }
}
