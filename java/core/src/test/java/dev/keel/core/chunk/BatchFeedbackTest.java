package dev.keel.core.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BatchFeedbackTest {
    @Test void tcpInteractionsResumeCautiouslyOnClearDistantPaths() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.sent(0);
        feedback.sent(50_000_000);
        feedback.sent(100_000_000);
        feedback.sent(150_000_000);
        feedback.sent(200_000_000);
        feedback.acknowledged(150_000_000, 9);
        assertEquals(2, feedback.limitTcp(1, 9, 50, 0, 135_000_000, true));
        feedback.acknowledged(200_000_000, 9);
        feedback.acknowledged(250_000_000, 9);
        assertEquals(3, feedback.limitTcp(2, 9, 50, 0, 135_000_000, true));
        assertEquals(1, feedback.limitTcp(3, 1, 50, 0, 135_000_000, true));
        assertEquals(2, feedback.limitTcp(4, 9, 50, 0, 105_000_000, true));
        assertEquals(2, feedback.limitTcp(5, 9, 50, 0, 0, true));
        feedback.acknowledged(350_000_000, 9);
        assertEquals(2, feedback.limitTcp(6, 9, 50, 0, 135_000_000, true));
        assertEquals(2, feedback.limitTcp(7, 9, 50, 0, Long.MAX_VALUE, true));
    }

    @Test void droppedAndCollidingPositionsCannotCreateFalseTimings() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.requested(42, 10);
        feedback.ready(42, 40);
        feedback.selected(42, 51);
        feedback.selected(42, 52);
        feedback.selected(43, 60);
        assertEquals(30, feedback.readyMean());
        assertEquals(11, feedback.queueMean());
        assertEquals(1, feedback.queueSamples());
        feedback.requested(0, 80);
        feedback.requested((1L << 32) | 31, 100);
        feedback.ready(0, 120);
        assertEquals(1, feedback.readySamples());
    }

    @Test void pressureNeedsSeveralTicksAndNeverIncreasesTheQuota() {
        BatchFeedback feedback = new BatchFeedback();
        for (int i = 1; i <= 2; i++) assertEquals(20, feedback.limit(i, 20, 45, 48_000_000, 0, false));
        assertEquals(6, feedback.limit(3, 20, 45, 48_000_000, 0, false));
        assertFalse(feedback.allowExpensiveCompression());
        assertEquals(2, feedback.limit(4, 20, 45, 48_000_000, 0, true));
        assertEquals(1, feedback.limit(5, 1, 45, 48_000_000, 0, true));
        assertEquals(0, feedback.limit(6, 0, 45, 48_000_000, 0, true));
        assertEquals(20, feedback.limit(12, 20, 45, 12_000_000, 0, false));
        assertTrue(feedback.allowExpensiveCompression());
        feedback.idle();
        assertEquals(0, feedback.backlog());
    }

    @Test void measuresOrderedAcksAndDiscountsBaseRtt() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.acknowledged(5, 100);
        feedback.sent(0);
        feedback.sent(50_000_000);
        feedback.acknowledged(220_000_000, 3);
        assertEquals(220000, feedback.ackMicros());
        assertEquals(10, feedback.limit(1, 10, 50, 0, 180_000, true));
        assertEquals(2, feedback.limit(2, 10, 50, 0, 10_000, true));
        feedback.acknowledged(250_000_000, Float.NaN);
        assertEquals(215000, feedback.ackMicros());
        assertEquals(220000, feedback.peakMicros());
        assertEquals(3, feedback.demand());
        assertEquals(2, feedback.batches());
    }

    @Test void tcpDiscountsLoginRttButStillHonorsServerAndWindowLimits() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.sent(0);
        feedback.sent(50_000_000);
        feedback.acknowledged(190_000_000, 9);
        for (int tick = 1; tick <= 8; tick++) {
            assertEquals(9, feedback.limitTcp(tick, 9, 50, 0, 120_000_000, false));
        }
        assertEquals(2, feedback.limitTcp(9, 9, 50, 0, 120_000_000, true));
        assertEquals(0, feedback.limitTcp(10, 0, 50, 0, 120_000_000, false));
        for (int tick = 11; tick <= 13; tick++) {
            feedback.limitTcp(tick, 9, 50, 45_000_000, 120_000_000, false);
        }
        assertEquals(7, feedback.limitTcp(14, 9, 50, 45_000_000, 120_000_000, false));
    }

    @Test void tcpDrainsAnEstablishedQueueButForgetsItAcrossSchedulingGaps() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.sent(0);
        feedback.sent(150_000_000);
        feedback.sent(200_000_000);
        feedback.acknowledged(200_000_000, 9);
        for (int tick = 1; tick <= 6; tick++) {
            assertEquals(tick < 3 ? 9 : tick < 6 ? 7 : 4,
                    feedback.limitTcp(tick, 9, 50, 0, 80_000_000, false));
        }
        feedback.acknowledged(250_000_000, 9);
        assertEquals(175_000, feedback.ackMicros());
        assertEquals(4, feedback.limitTcp(7, 9, 50, 0, 80_000_000, false));
        assertEquals(9, feedback.limitTcp(9, 9, 50, 0, 80_000_000, false));
        for (int tick = 10; tick <= 12; tick++) {
            feedback.limitTcp(tick, 9, 50, 0, 0, false);
        }
        assertEquals(7, feedback.limitTcp(13, 9, 50, 0, 0, false));
    }

    @Test void stalledTcpLoginCannotMaskSevereBatchDelay() {
        BatchFeedback feedback = new BatchFeedback();
        feedback.sent(0);
        feedback.sent(50_000_000);
        feedback.acknowledged(800_000_000, 9);
        feedback.limitTcp(1, 9, 50, 0, Long.MAX_VALUE, false);
        feedback.limitTcp(2, 9, 50, 0, Long.MAX_VALUE, false);
        assertEquals(7, feedback.limitTcp(3, 9, 50, 0, Long.MAX_VALUE, false));
    }

    @Test void extraClientDelayExtendsFlightButStopsClearTheLead() {
        ChunkMotion motion = new ChunkMotion();
        for (int i = 0; i < 8; i++) motion.sample(i, 2 * i, 100, 0, true);
        assertTrue(motion.priority(0, 0, 0, 0, 5000, 180000, 60).score(5, 0)
                < motion.priority(0, 0, 0, 0, 5000).score(5, 0));
        motion.sample(8, 14, 100, 0, true);
        assertEquals(25, motion.priority(0, 0, 0, 0, 5000, 180000, 60).score(5, 0));
    }
}
