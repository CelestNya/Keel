package dev.nettest.netty;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrafficFormatTest {
    @Test
    void formatsBinaryUnits() {
        assertEquals("512 B", TrafficFormat.bytes(512));
        assertEquals("1.50 KiB", TrafficFormat.bytes(1536));
        assertEquals("12.3 KiB/s", TrafficFormat.rate(12.3 * 1024));
        assertEquals("200 MiB", TrafficFormat.bytes(200L << 20));
    }

    @Test
    void formatsPercentagesAndDurations() {
        assertEquals("-", TrafficFormat.percent(1, 0));
        assertEquals("42.0%", TrafficFormat.percent(42, 100));
        assertEquals("45s", TrafficFormat.duration(45_900));
        assertEquals("2m05s", TrafficFormat.duration(125_000));
        assertEquals("1h02m", TrafficFormat.duration(3_725_000));
    }
}
