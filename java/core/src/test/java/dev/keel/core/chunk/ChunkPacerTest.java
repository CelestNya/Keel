package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPacerTest {
    private final ChunkPacer pacer = new ChunkPacer("cubic", new TerrainPool());

    @Test
    void interactionUsesObservedEgressAndChargesNativeBacklog() {
        int idle = pacer.limit(1, 0, 80_000, 80_000, 1 << 20, 0, false, 0, 1000);
        assertTrue(idle > 2);
        assertEquals(2, pacer.limit(2, 0, 80_000, 80_000, 1 << 20, 0, true, 0, 13000));
        assertEquals(1, pacer.limit(3, 0, 80_000, 80_000, 1 << 20, 0, true, 6000, 25000));
        assertEquals(0, pacer.limit(4, 0, 80_000, 80_000, 1 << 20, 0, true, 12000, 37000));
        assertTrue(pacer.bandwidthLimited());
        assertEquals(idle, pacer.limit(5, 0, 80_000, 80_000, 1 << 20, 0, false, 0, 49000));
        assertEquals(idle, pacer.limit(30, 0, 80_000, 80_000, 1 << 20, 0, false, 0, 49000));
        assertFalse(pacer.bandwidthLimited());
    }

    @Test
    void interactionCannotBypassAcksOrStarveAnOversizedChunk() {
        assertEquals(0, pacer.limit(1, 0, 120_000, 50_000, 1200, 3, true, 0, 100));
        assertTrue(pacer.bandwidthLimited());
        assertEquals(1, pacer.limit(2, 0, 120_000, 50_000, 1200, 0, true, 0, 200));
        for (int tick = 3; tick <= 12; tick++) {
            pacer.limit(tick, 0, 50_000, 50_000, 1200, 0, true, 0, 100L * tick);
        }
        assertFalse(pacer.bandwidthLimited());
    }

    @Test
    void queueDelayDoesNotBuyMoreUnacknowledgedBatches() {
        assertEquals(0, pacer.limit(1, 0, 80_000, 80_000, 24_576, 4));
        assertEquals(0, pacer.limit(2, 0, 400_000, 80_000, 24_576, 4));
        assertEquals(1, pacer.limit(3, 0, 400_000, 80_000, 24_576, 3));
        assertEquals(3, pacer.limit(4, 0, 80_000, 80_000, 24_576, 3));
    }

    @Test
    void expensiveBatchesReduceTheNextBudgetAndCheapBatchesRecover() {
        assertEquals(4, budget(1, 0));
        pacer.sent(1, 0, 2);
        int reduced = budget(2, 96 << 10);
        assertTrue(reduced < 4);
        for (int i = 2; i < 16; i++) {
            pacer.sent(i, 96 << 10, 1);
            budget(i + 1, 97 << 10);
        }
        assertTrue(budget(17, 0) > 4);
    }

    @Test
    void ignoresIdleGapsUnflushedBatchesAndUnavailablePathStats() {
        pacer.sent(1, 0, 1);
        assertEquals(4, budget(10, 1 << 20));
        pacer.sent(10, 42, 3);
        assertEquals(4, budget(11, 42));
        assertEquals(Integer.MAX_VALUE, pacer.limit(12, 0, 0, 0, 123, 6));
        assertEquals(Integer.MAX_VALUE, pacer.limit(13, 0, 100_000, 0, 0, 6));
    }

    @Test
    void leavesRoomForFastPathsAndMakesProgressOnSmallWindows() {
        assertTrue(pacer.limit(1, 0, 1_000, 1_000, 12_288, 1) >= 64);
        assertEquals(1, pacer.limit(2, 0, 600_000, 500_000, 2_400, 9));
    }

    @Test
    void onlyBbrNeedsAnIndependentProbeBudget() {
        for (String controller : new String[]{"cubic", "newreno"}) {
            assertEquals(100, new ChunkPacer(controller, new TerrainPool()).limit(1, 0, 50_000, 50_000, 614_400, 0));
        }
        ChunkPacer bbr = new ChunkPacer("BBR", new TerrainPool());
        assertEquals(10, bbr.limit(1, 0, 50_000, 50_000, 614_400, 0));
        assertEquals(1, bbr.limit(2, 0, 50_000, 50_000, 2_400, 0));
        assertEquals(0, bbr.limit(3, 0, 50_000, 50_000, 614_400, 3));
    }

    @Test
    void aLargeEncodedBatchDefersTerrainButCannotStarveIt() {
        ChunkPacer bbr = new ChunkPacer("bbr", new TerrainPool());
        assertEquals(4, bbr.limit(1, 0, 80_000, 80_000, 1 << 20, 0));
        bbr.sent(1, 0, 1);
        assertEquals(0, bbr.limit(2, 96 << 10, 180_000, 80_000, 1 << 20, 1));
        for (int tick = 3; tick < 40; tick++) {
            if (bbr.limit(tick, 96 << 10, 180_000, 80_000, 1 << 20, 0) > 0) {
                return;
            }
        }
        fail("One expensive chunk should fit after enough refills");
    }

    private int budget(int tick, long wireBytes) {
        return pacer.limit(tick, wireBytes, 100_000, 90_000, 49_152, 0);
    }
}
