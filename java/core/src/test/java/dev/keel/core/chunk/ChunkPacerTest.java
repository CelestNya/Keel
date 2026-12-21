package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPacerTest {
    private final ChunkPacer pacer = new ChunkPacer();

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

    private int budget(int tick, long wireBytes) {
        return pacer.limit(tick, wireBytes, 100_000, 90_000, 49_152, 0);
    }
}
