package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainPoolTest {
    private final TerrainPool pool = new TerrainPool();

    @Test
    void membershipChangesRedistributeTheSameCapacityWithoutBankingIdleTime() {
        sample(1, 4);
        assertEquals(6144, sample(2, 4));
        assertEquals(6144, sample(3, 8));
        assertEquals(3072, sample(4, 4));
        assertEquals(6144, sample(5, 1));
        assertEquals(12345, pool.share(6, 0, 0, 12345, 80_000, 0));
        sample(7, 4);
        assertEquals(6144, sample(8, 4));
        assertEquals(9999, pool.share(10, 0, 0, 9999, 80_000, 0));
    }

    @Test
    void aSingleSlowPathRetainsItsLocalLimitWithoutThrottlingHealthyPeers() {
        for (int tick = 1; tick <= 3; tick++) {
            assertEquals(2048, pool.share(tick, 2048, 300_000, 2048, 350_000, 0));
            double fast = pool.share(tick, 6144, 5000, 12288, 80_000, 0);
            if (tick == 3) {
                assertTrue(fast > 6144);
            }
        }
    }

    @Test
    void sharedQueuePressureCutsTheNextGrantRegardlessOfSenderOrder() {
        sample(1, 4);
        for (int i = 0; i < 4; i++) {
            assertEquals(6144, pool.share(2, 6144, 55_000, 20_000, 80_000, 0));
        }
        double reduced = sample(3, 4);
        assertTrue(reduced < 6144);
        assertEquals(reduced, sample(4, 4));
        assertEquals(12288, new TerrainPool().share(4, 0, 0, 12288, 80_000, 0));
    }

    @Test
    void playersWithDifferentChunkSizesReceiveComparableBytes() {
        TerrainBudget cheap = new TerrainBudget(pool);
        TerrainBudget expensive = new TerrainBudget(pool);
        long a = 0;
        long b = 0;
        long sentA = 0;
        long sentB = 0;
        for (int tick = 1; tick <= 150; tick++) {
            sentA = cheap.limit(tick, sentA, 105_000, 80_000, 2048) * 2048L;
            sentB = expensive.limit(tick, sentB, 165_000, 140_000, 16_384) * 16_384L;
            a += sentA;
            b += sentB;
        }
        assertTrue(a > 800_000);
        assertEquals((double) a, (double) b, 16_384);
    }

    @Test
    void fastStartRequiresAWholeClearGroupAndRespectsTheLocalRate() {
        for (int i = 0; i < 3; i++) pool.share(1, 0, 0, 32768, 1000, 0);
        assertEquals(32768, pool.share(2, 0, 0, 65536, 5000, 0));
        assertEquals(12288, pool.share(2, 0, 0, 12288, 1000, 0));
        assertEquals(6144, pool.share(2, 0, 0, 32768, 5001, 0));
        for (int i = 0; i < 3; i++) {
            assertEquals(6144, pool.share(3, 0, 0, 32768, 1000, 0));
        }
        assertEquals(32768, pool.share(4, 0, 0, 32768, 1000, 0));
    }

    @Test
    void busyServerDropsTheFloorImmediatelyAndNeedsOneClearTickToRecover() {
        for (int i = 0; i < 2; i++) pool.share(1, 0, 0, 32768, 1000, 34_999_999);
        for (int i = 0; i < 2; i++) {
            assertEquals(32768, pool.share(2, 0, 0, 32768, 1000, 34_999_999));
        }
        for (int i = 0; i < 2; i++) {
            assertEquals(6144, pool.share(3, 0, 0, 32768, 1000, 35_000_000));
        }
        for (int i = 0; i < 2; i++) {
            assertEquals(6144, pool.share(4, 0, 0, 32768, 1000, 20_000_000));
        }
        assertEquals(32768, pool.share(5, 0, 0, 32768, 1000, 20_000_000));
    }

    private double sample(int tick, int players) {
        double first = pool.share(tick, 5000, 25_000, 12288, 80_000, 0);
        for (int i = 1; i < players; i++) {
            assertEquals(first, pool.share(tick, 5000, 25_000, 12288, 80_000, 0));
        }
        return first;
    }
}
