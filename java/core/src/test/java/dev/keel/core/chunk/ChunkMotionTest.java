package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkMotionTest {
    private final ChunkMotion motion = new ChunkMotion();

    private void east() {
        for (int tick = 0; tick <= 8; tick++) {
            motion.sample(tick, 4 * tick, 0);
        }
    }

    @Test
    void flightFollowsTravelEvenWhenLookingBack() {
        east();
        ChunkPriority priority = motion.priority(2, 0, -1, 0, 100000);
        assertTrue(priority.score(5, 0) < priority.score(0, 0));
        assertTrue(priority.score(4, 0) < priority.score(5, 0));
        assertTrue(priority.score(3, 1) < priority.score(4, 0));
        assertTrue(priority.score(0, 0) < priority.score(12, 0));
    }

    @Test
    void rttExtendsLookaheadOnlyUpToTheCap() {
        east();
        double near = motion.priority(2, 0, 0, 0, 0).score(7, 0);
        double far = motion.priority(2, 0, 0, 0, 400000).score(7, 0);
        assertTrue(far < near);
        assertEquals(far, motion.priority(2, 0, 0, 0, 2000000).score(7, 0));
    }

    @Test
    void turnStopTeleportAndTickGapDiscardStalePredictions() {
        east();
        motion.sample(9, 28, 0);
        ChunkPriority reversed = motion.priority(1, 0, 1, 0, 0);
        assertTrue(reversed.score(-1, 0) < reversed.score(3, 0));
        for (int tick = 10; tick <= 13; tick++) {
            motion.sample(tick, 28, 0);
        }
        assertEquals(9, motion.priority(1, 0, 0, 0, 0).score(4, 0));
        motion.sample(14, 500, 0);
        assertEquals(9, motion.priority(31, 0, 0, 0, 0).score(34, 0));
        motion.sample(15, 504, 0);
        motion.sample(25, 526, 0);
        assertEquals(9, motion.priority(32, 0, 0, 0, 0).score(35, 0));
    }

    @Test
    void walkingUsesViewDirection() {
        for (int tick = 0; tick < 10; tick++) {
            motion.sample(tick, -tick * 0.3, 0);
        }
        ChunkPriority priority = motion.priority(-1, 0, 1, 0, 300000);
        assertTrue(priority.score(2, 0) < priority.score(-4, 0));
    }
}
