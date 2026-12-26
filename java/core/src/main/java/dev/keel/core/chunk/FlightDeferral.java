package dev.keel.core.chunk;

import java.util.Arrays;

/** First-ready ticks for one steady flight. Missing or evicted entries are always eligible. */
public final class FlightDeferral {
    public interface View {
        boolean contains(int x, int z);
    }

    private static final int SLOTS = 256;
    private final long[] positions = new long[SLOTS];
    private final int[] ticks = new int[SLOTS];

    public FlightDeferral() {
        // Outside the world border; packed chunk zero is a valid key.
        Arrays.fill(positions, Long.MIN_VALUE);
    }

    /** Called only on a successful insertion into vanilla's pending set. */
    public void ready(long position, int tick) {
        int slot = slot(position);
        positions[slot] = position;
        ticks[slot] = tick;
    }

    public boolean recent(long position, int tick) {
        int slot = slot(position);
        int age = tick - ticks[slot];
        return positions[slot] == position && age >= 0 && age < 10;
    }

    private static int slot(long position) {
        return ((int) position + 17 * (int) (position >>> 32)) & (SLOTS - 1);
    }
}
