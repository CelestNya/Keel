package dev.keel.core.chunk;

/** Immutable per-batch scoring policy. Lower scores are sent first. */
public final class ChunkPriority {
    private final int x;
    private final int z;
    private final double forwardX;
    private final double forwardZ;
    private final double travelX;
    private final double travelZ;
    private final double lead;

    public ChunkPriority(int x, int z, double forwardX, double forwardZ) {
        this(x, z, forwardX, forwardZ, 0, 0, 0);
    }

    ChunkPriority(int x, int z, double forwardX, double forwardZ,
                  double travelX, double travelZ, double lead) {
        this.x = x;
        this.z = z;
        this.forwardX = forwardX;
        this.forwardZ = forwardZ;
        this.travelX = travelX;
        this.travelZ = travelZ;
        this.lead = lead;
    }

    /** Translate the candidate backwards to test the projected view against the actual tracking shape. */
    public boolean expires(int targetX, int targetZ, FlightDeferral.View view) {
        int dx = targetX - x;
        int dz = targetZ - z;
        if ((Math.abs(dx) <= 3 && Math.abs(dz) <= 3) || dx * travelX + dz * travelZ >= 0) {
            return false;
        }
        double projection = Math.max(1, Math.min(2, lead));
        return view.contains(targetX, targetZ)
                && !view.contains(targetX - (int) Math.round(projection * travelX), targetZ - (int) Math.round(projection * travelZ));
    }

    /** Keep the 3x3 neighborhood first, then rank the path from here to the predicted position. */
    public double score(int targetX, int targetZ) {
        double dx = (double) targetX - x;
        double dz = (double) targetZ - z;
        double distance = dx * dx + dz * dz;
        if (distance <= 2) {
            return distance;
        }
        double ahead = Math.max(0, dx * forwardX + dz * forwardZ);
        double view = distance - Math.min(distance * 0.45, ahead * ahead * 0.45);
        if (lead == 0) {
            return view;
        }

        // Squared distance to a bounded segment. A small travel cost breaks ties
        // in favor of nearer chunks instead of skipping over the path itself.
        double along = Math.max(0, Math.min(lead, dx * travelX + dz * travelZ));
        double lateralX = dx - along * travelX;
        double lateralZ = dz - along * travelZ;
        double corridor = 2.05 + lateralX * lateralX + lateralZ * lateralZ + along * along * 0.06;
        double blend = Math.min(1, lead);
        return Math.min(view + (distance - view) * blend, corridor);
    }
}
