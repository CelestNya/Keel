package dev.keel.netty;

/** Five one-second intervals of a cumulative byte counter. Confined to its sampling thread. */
public final class TrafficWindow {
    private final long[] times = new long[5];
    private final long[] samples = new long[5];
    private int count;
    private int next;
    private long bytes;
    private double rate;

    public void sample(long millis, long total) {
        int oldest = count < times.length ? 0 : next;
        long elapsed = millis - times[oldest];
        if (total < bytes || elapsed <= 0 || elapsed > 6000) {
            count = next = 0;
        }
        rate = count == 0 ? 0 : (total - samples[oldest]) * 1000.0 / elapsed;
        bytes = total;
        times[next] = millis;
        samples[next] = total;
        next = (next + 1) % times.length;
        count = Math.min(count + 1, times.length);
    }

    public double rate() {
        return rate;
    }

    public long bytes() {
        return bytes;
    }
}
