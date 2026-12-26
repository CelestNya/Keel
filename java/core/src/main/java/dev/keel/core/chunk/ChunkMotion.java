package dev.keel.core.chunk;

/** Server tick position samples work for client-driven flight even when entity velocity is stale. */
public final class ChunkMotion {
    private static final double MAX_BLOCKS_PER_TICK = 12.0;
    private static final double MIN_SPEED = 0.55;
    private static final double MAX_LEAD = 5.0;
    private static final double FLIGHT_SPEED = 2.0;
    private static final int STEADY_TICKS = 2;

    private boolean initialized;
    private int lastTick;
    private double lastX;
    private double lastY;
    private double lastZ;
    private double vx;
    private double vz;
    private boolean flying;
    private int steadyTicks;

    public void sample(int tick, double x, double z) {
        sample(tick, x, 0, z, false);
    }

    public void sample(int tick, double x, double y, double z, boolean airborneFlight) {
        int elapsed = tick - lastTick;
        if (initialized && elapsed == 0 && x == lastX && y == lastY && z == lastZ && flying == airborneFlight) {
            return;
        }
        double dx = x - lastX;
        double dy = y - lastY;
        double dz = z - lastZ;
        boolean landed = flying && !airborneFlight;
        flying = airborneFlight;
        lastX = x;
        lastY = y;
        lastZ = z;
        lastTick = tick;
        double limit = MAX_BLOCKS_PER_TICK * elapsed;
        double horizontal = dx * dx + dz * dz;
        if (!initialized || landed || elapsed < 1 || elapsed > 4 || horizontal + dy * dy > limit * limit) {
            initialized = true;
            steadyTicks = 0;
            vx = vz = 0;
            return;
        }
        // Compare the raw step to the previous heading before smoothing can hide a turn.
        double dot = dx * vx + dz * vz;
        boolean turn = dot < 0 || dot * dot < 0.75 * horizontal * (vx * vx + vz * vz);
        if (!flying || elapsed != 1 || turn || horizontal < FLIGHT_SPEED * FLIGHT_SPEED || dy < -1) {
            steadyTicks = 0;
        } else if (steadyTicks < STEADY_TICKS) {
            steadyTicks++;
        }
        double weight = turn || (flying && horizontal == 0) ? 1.0 : 0.5;
        vx += (dx / elapsed - vx) * weight;
        vz += (dz / elapsed - vz) * weight;
    }

    public boolean canDefer() {
        return steadyTicks == STEADY_TICKS;
    }

    public ChunkPriority priority(int centerX, int centerZ, double lookX, double lookZ, long rttMicros) {
        return priority(centerX, centerZ, lookX, lookZ, rttMicros, 0, 0);
    }

    public ChunkPriority priority(int centerX, int centerZ, double lookX, double lookZ,
                                  long rttMicros, long ackMicros, int pending) {
        double speed = Math.sqrt(vx * vx + vz * vz);
        if (speed <= MIN_SPEED) {
            return new ChunkPriority(centerX, centerZ, lookX, lookZ);
        }
        // Look ahead by a short render/loading allowance plus up to eight ticks of RTT.
        double ticks = 12 + Math.min(8, Math.max(0, rttMicros) / 50_000.0);
        if (flying && pending > 0) {
            // Extend the corridor for client processing and queued work. Avoid counting RTT twice.
            ticks += Math.min(6, Math.max(0, ackMicros - rttMicros) / 50_000.0 + pending / 32.0);
        }
        double lead = Math.min(MAX_LEAD, (speed - MIN_SPEED) * ticks / 16);
        return new ChunkPriority(centerX, centerZ, lookX, lookZ, vx / speed, vz / speed, lead);
    }
}
