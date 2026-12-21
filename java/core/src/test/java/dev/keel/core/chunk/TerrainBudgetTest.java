package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainBudgetTest {
    private final TerrainBudget budget = new TerrainBudget(new TerrainPool());

    @Test
    void onlyAnUnqueuedShortLoginGetsTheLargerStart() {
        assertEquals(10, budget.limit(1, 0, 55_000, 50_000, 3072));
        assertEquals(4, budget.limit(5, 0, 55_000, 50_000, 3072));
        TerrainBudget queued = new TerrainBudget(new TerrainPool());
        assertEquals(4, queued.limit(0, 0, 85_000, 50_000, 3072));
    }

    @Test
    void fastPathsRampUpOnlyWhenThePreviousBatchUsedTheBudget() {
        int count = budget.limit(1, 0, 51_000, 50_000, 6144);
        for (int tick = 2; tick <= 10; tick++) {
            count = budget.limit(tick, count * 6144L, 51_000, 50_000, 6144);
        }
        assertTrue(count >= 32);
        assertEquals(2, budget.limit(20, 0, 51_000, 50_000, 6144));
        for (int tick = 21; tick <= 100; tick++) {
            assertTrue(budget.limit(tick, 0, 51_000, 50_000, 6144) <= 3);
        }
    }

    @Test
    void backsOffOncePerRoundTripAndRecoversWhenTheQueueDrains() {
        int count = budget.limit(1, 0, 80_000, 80_000, 1024);
        assertEquals(12, count);
        for (int tick = 2; tick <= 5; tick++) {
            count = budget.limit(tick, count * 1024L, 160_000, 80_000, 1024);
            assertEquals(9, count);
        }
        assertTrue(budget.limit(6, count * 1024L, 80_000, 80_000, 1024) > count);
    }

    @Test
    void fractionalCreditPaysForWholeChunksWithoutRoundingUpEveryTick() {
        int total = 0;
        int count = 0;
        for (int tick = 1; tick <= 100; tick++) {
            count = budget.limit(tick, count * 5120L, 115_000, 80_000, 5120);
            total += count;
        }
        assertEquals(240, total);
    }
}
