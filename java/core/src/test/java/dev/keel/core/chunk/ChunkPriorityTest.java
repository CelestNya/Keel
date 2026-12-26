package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPriorityTest {
    @Test
    void onlyRearChunksLeavingTheActualViewExpire() {
        ChunkPriority east = new ChunkPriority(-12, 9, -1, 0, 1, 0, 5);
        FlightDeferral.View view = (x, z) -> Math.abs(x + 12) <= 8 && Math.abs(z - 9) <= 8;
        assertTrue(east.expires(-19, 9, view));
        assertFalse(east.expires(-19, 9, (x, z) -> Math.abs(x + 12) <= 9));
        assertFalse(east.expires(-18, 9, view));
        assertFalse(east.expires(-21, 9, view));
        assertFalse(east.expires(-4, 9, view));
        assertFalse(east.expires(-12, 17, view));
    }

    @Test
    void diagonalFlightProtectsSevenBySevenAndRanksImmediateNeighborsFirst() {
        double unit = Math.sqrt(0.5);
        ChunkPriority flight = new ChunkPriority(0, 0, 0, 0, unit, -unit, 5);
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                assertFalse(flight.expires(x, z, (a, b) -> Math.abs(a) <= 3 && Math.abs(b) <= 3));
                assertEquals(Math.max(Math.abs(x), Math.abs(z)) <= 1, flight.score(x, z) <= 2);
            }
        }
        FlightDeferral.View circle = (x, z) -> x * x + z * z <= 49;
        assertTrue(flight.expires(-4, 4, circle));
        assertFalse(flight.expires(4, -4, circle));
        assertFalse(new ChunkPriority(0, 0, unit, -unit).expires(-4, 4, circle));
    }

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
