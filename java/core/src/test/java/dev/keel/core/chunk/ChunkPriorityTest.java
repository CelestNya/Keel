package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPriorityTest {
    @Test
    void favorsForwardTerrainButNeverOvertakesImmediateNeighbors() {
        ChunkPriority east = new ChunkPriority(-12, 9, 1, 0);
        assertTrue(east.score(-11, 8) < east.score(-10, 9));
        assertTrue(east.score(-8, 9) < east.score(-15, 9));
        assertTrue(east.score(-8, 9) < east.score(-12, 13));
        assertTrue(east.score(-4, 9) > east.score(-16, 9));
        assertEquals(0, east.score(-12, 9));
    }

    @Test
    void verticalViewPreservesDistanceOrdering() {
        ChunkPriority vertical = new ChunkPriority(0, 0, 0, 0);
        assertEquals(25, vertical.score(3, 4));
        assertEquals(25, vertical.score(-5, 0));
    }
}
