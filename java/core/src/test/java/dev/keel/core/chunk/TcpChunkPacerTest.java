package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TcpChunkPacerTest {
    @Test
    void interactionTrimsOnlyExcessBatchesAndClearsWithoutIdleDebt() {
        TcpChunkPacer pacer = new TcpChunkPacer(80_000_000L, 40);
        assertEquals(Integer.MAX_VALUE, pacer.limit(1, true));
        assertEquals(6, pacer.limit(2, true));
        assertEquals(5, pacer.limit(3, true));
        assertEquals(0, pacer.limit(4, true));
        assertEquals(Integer.MAX_VALUE, pacer.limit(4, false));
        assertEquals(Integer.MAX_VALUE, pacer.limit(0, true));
        TcpChunkPacer distant = new TcpChunkPacer(160_000_000L, 80);
        assertEquals(Integer.MAX_VALUE, distant.limit(3, true));
        assertEquals(11, distant.limit(4, true));
    }

    @Test
    void onlyFirstAckUpdatesWindowAndInteractionNeverOverridesIt() {
        TcpChunkPacer pacer = new TcpChunkPacer(80_000_000L, 40);
        pacer.sent(1, 0);
        pacer.sent(50_000_001L, 1);
        pacer.acknowledged(100_000_001L);
        pacer.acknowledged(900_000_001L);
        assertEquals(0, pacer.limit(3, false));
        assertEquals(0, pacer.limit(3, true));
        pacer.sent(1_000_000_000L, 0);
        pacer.acknowledged(2_000_000_000L);
        assertEquals(Integer.MAX_VALUE, pacer.limit(9, false));
        assertEquals(0, pacer.limit(10, false));
    }
}
