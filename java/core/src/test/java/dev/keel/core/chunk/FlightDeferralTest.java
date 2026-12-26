package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.LongPredicate;

import static org.junit.jupiter.api.Assertions.*;

class FlightDeferralTest {
    private final FlightDeferral flight = new FlightDeferral();

    @Test
    void deadlineRunsFromReadinessAcrossStallsAndTickWrap() {
        int start = Integer.MAX_VALUE - 4;
        assertFalse(flight.recent(0, 0));
        flight.ready(0, start);
        assertFalse(flight.recent(0, start - 1));
        assertTrue(flight.recent(0, start));
        assertTrue(flight.recent(0, start + 9));
        assertFalse(flight.recent(0, start + 10));
        assertFalse(flight.recent(0, start + 50));
    }

    @Test
    void slotCollisionReleasesTheOldChunkInsteadOfRenewingIt() {
        flight.ready(1, 10);
        flight.ready(257, 11);
        assertFalse(flight.recent(1, 11));
        assertTrue(flight.recent(257, 11));
    }

    @Test
    void filteringBeforeQuotaLeavesRearChunkPendingUntilItBecomesEligible() {
        // Model both vanilla stream paths with packed positions on z = 0.
        long rear = Integer.toUnsignedLong(-8);
        Set<Long> pending = new LinkedHashSet<>(Arrays.asList(rear, 0L, 8L));
        pending.forEach(pos -> flight.ready(pos, 20));
        ChunkPriority east = new ChunkPriority(0, 0, -1, 0, 1, 0, 2);
        FlightDeferral.View view = (x, z) -> Math.abs(x) <= 8;
        LongPredicate eligible = pos -> !flight.recent(pos, 29) || !east.expires((int) pos, 0, view);
        Long[] batch = pending.stream().filter(eligible::test).limit(2).toArray(Long[]::new);
        assertArrayEquals(new Long[]{0L, 8L}, batch);
        assertEquals(3, pending.size());
        pending.removeAll(Arrays.asList(batch)); // Vanilla commits only the selected batch.
        assertEquals(0, pending.stream().mapToLong(Long::longValue).filter(eligible).count());
        assertTrue(pending.contains(rear));
        assertFalse(flight.recent(rear, 30));
    }
}
