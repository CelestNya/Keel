package dev.keel.netty.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkProgressTest {
    @Test
    void measuresDeliveredDeltasInsideTheWindowOnly() {
        ChunkProgress first = new ChunkProgress();
        ChunkProgress second = new ChunkProgress();
        ChunkProgress[] players = {first, second};
        first.start(1, 300);
        first.received(2, 500);
        second.start(2, 100);
        first.received(3, 600);
        second.received(4, 200);
        assertEquals(0.5, ChunkProgress.fairness(players, 2, 3));
        assertEquals(1, ChunkProgress.fairness(players, 2, 4));
        assertEquals(0, ChunkProgress.fairness(players, 4, 5));
    }

    @Test
    void rejectsNonOverlappingWorkloads() {
        ChunkProgress first = new ChunkProgress();
        ChunkProgress second = new ChunkProgress();
        first.start(1, 100);
        first.received(2, 200);
        second.start(3, 100);
        second.received(4, 200);
        assertThrows(IllegalStateException.class, () -> ChunkProgress.report(new ChunkProgress[]{first, second}));
    }
}
