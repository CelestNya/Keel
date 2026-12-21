package dev.keel.netty.benchmark;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Delivered Keel stream bytes sampled at chunk boundaries while every player still needs terrain. */
final class ChunkProgress {
    private long start;
    private final List<Long> times = new ArrayList<>();
    private final List<Long> totals = new ArrayList<>();

    void start(long now, long bytes) {
        start = now;
        received(now, bytes);
    }

    void received(long now, long bytes) {
        times.add(now);
        totals.add(bytes);
    }

    long end() {
        return times.get(times.size() - 1);
    }

    private long through(long time) {
        for (int i = times.size() - 1; i >= 0; i--) {
            if (times.get(i) <= time) {
                return totals.get(i);
            }
        }
        return 0;
    }

    static double fairness(ChunkProgress[] players, long from, long to) {
        double sum = 0;
        double squares = 0;
        for (ChunkProgress player : players) {
            double bytes = player.through(to) - player.through(from);
            sum += bytes;
            squares += bytes * bytes;
        }
        return squares == 0 ? 0 : sum * sum / (players.length * squares);
    }

    static void report(ChunkProgress[] players) {
        long from = Long.MIN_VALUE;
        long to = Long.MAX_VALUE;
        for (ChunkProgress player : players) {
            from = Math.max(from, player.start);
            to = Math.min(to, player.end());
        }
        if (to <= from) {
            throw new IllegalStateException("Loads did not overlap");
        }
        long second = TimeUnit.SECONDS.toNanos(1);
        double sum = 0;
        int windows = 0;
        for (long t = from; t + second <= to; t += second) {
            sum += fairness(players, t, t + second);
            windows++;
        }
        System.out.printf(Locale.ROOT, "players=%d overlap_ms=%d jain=%.5f windows=%d mean_1s=%.5f%n",
                players.length, TimeUnit.NANOSECONDS.toMillis(to - from), fairness(players, from, to),
                windows, windows == 0 ? Double.NaN : sum / windows);
    }
}
