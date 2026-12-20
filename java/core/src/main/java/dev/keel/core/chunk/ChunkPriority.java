package dev.keel.core.chunk;

/** Immutable per-batch scoring policy. Lower scores are sent first. */
public final class ChunkPriority {
    private final int x;
    private final int z;
    private final double forwardX;
    private final double forwardZ;

    public ChunkPriority(int x, int z, double forwardX, double forwardZ) {
        this.x = x;
        this.z = z;
        this.forwardX = forwardX;
        this.forwardZ = forwardZ;
    }

    /** Keep the player's 3x3 neighborhood first. Looking vertically removes the bias. */
    public double score(int targetX, int targetZ) {
        double dx = (double) targetX - x;
        double dz = (double) targetZ - z;
        double distance = dx * dx + dz * dz;
        if (distance <= 2) {
            return distance;
        }
        double ahead = Math.max(0, dx * forwardX + dz * forwardZ);
        return distance - Math.min(distance * 0.45, ahead * ahead * 0.45);
    }
}
