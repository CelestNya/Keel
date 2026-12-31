package dev.keel.netty;

import io.netty.buffer.ByteBuf;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;

/** Estimates one direction of a vanilla stream with the default 256-byte compression threshold. */
final class VanillaTraffic {
    private static final Semaphore COPY_BUDGET = new Semaphore(4 << 20);
    private static final Executor WORKER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), task -> {
                Thread thread = new Thread(task, "Keel vanilla traffic sampler");
                thread.setDaemon(true);
                return thread;
            });

    private final class Ratio {
        private int packets;
        private int sampleIndex;
        private boolean submitted;
        private volatile double value;
        private long waitingBytes;
        private int waitingFrames;
        private Map<AtomicLong, Long> waitingBatches;

        // Event loop only. Randomize within each group to avoid following a periodic packet pattern.
        boolean shouldSample() {
            int index = packets++ - 2;
            if (index < 0) return true;
            if (index % 8 == 0) sampleIndex = ThreadLocalRandom.current().nextInt(8);
            return index % 8 == sampleIndex;
        }

        long estimate(int length, AtomicLong group) {
            if (!submitted) return length;
            if (value == 0) {
                // Keep counts only until the first compressed sample is available.
                synchronized (this) {
                    if (value == 0) {
                        waitingBytes += length;
                        // A busy sampler can span multiple bundles or chunk batches.
                        // Retain bounded size counters, never the packets themselves.
                        if (group != null && (waitingBatches == null || waitingBatches.size() < 128
                                || waitingBatches.containsKey(group))) {
                            if (waitingBatches == null) waitingBatches = new HashMap<>();
                            waitingBatches.merge(group, (long) length, Long::sum);
                        } else {
                            waitingFrames++;
                        }
                        return 0;
                    }
                }
            }
            return Math.round(length * value);
        }

        synchronized long observe(int length, int framed, AtomicLong group) {
            double observed = (double) framed / length;
            value = value == 0 ? observed : 0.75 * value + 0.25 * observed;
            long estimated = Math.round(waitingBytes * value);
            if (segments != null) {
                segments.add(group, framed, 1);
                if (waitingBatches != null) {
                    for (Map.Entry<AtomicLong, Long> entry : waitingBatches.entrySet()) {
                        segments.add(entry.getKey(), Math.round(entry.getValue() * value), 1);
                        waitingBytes -= entry.getValue();
                    }
                    waitingBatches = null;
                }
                if (waitingFrames > 0) segments.add(null, Math.round(waitingBytes * value), waitingFrames);
            }
            waitingBytes = 0;
            waitingFrames = 0;
            return framed + estimated;
        }
    }

    private final Map<String, Ratio> ratios = new HashMap<>();
    private final AtomicLong total = new AtomicLong();
    private final AtomicInteger pending = new AtomicInteger();
    private final Executor worker;
    private final VanillaSegments segments;
    private boolean compression;

    VanillaTraffic() {
        this(WORKER);
    }

    VanillaTraffic(Executor worker) {
        this(worker, null);
    }

    VanillaTraffic(VanillaSegments segments) {
        this(WORKER, segments);
    }

    VanillaTraffic(Executor worker, VanillaSegments segments) {
        this.worker = worker;
        this.segments = segments;
    }

    long bytes() {
        return total.get();
    }

    boolean pending() { return pending.get() != 0; }

    boolean compressed() { return compression; }

    void enableCompression(boolean clientbound) {
        if (!compression && clientbound) {
            // Vanilla sends the threshold just before login success. Keel suppresses that packet.
            count(4, null);
        }
        compression = true;
    }

    private void count(long framed, AtomicLong group) {
        if (segments != null) segments.add(group, framed, 1);
        total.addAndGet(framed);
    }

    void record(String type, ByteBuf buf, int index, int length) {
        AtomicLong group = segments == null ? null : segments.begin(type);
        if (!compression || length < 256) {
            int body = length + (compression ? 1 : 0);
            count(body + varIntSize(body), group);
            return;
        }

        Ratio ratio = ratios.computeIfAbsent(type, key -> new Ratio());
        if (!ratio.shouldSample() || !COPY_BUDGET.tryAcquire(length)) {
            count(ratio.estimate(length, group), group);
            return;
        }
        // Only samples need a copy and a queue slot. Never retain a Netty buffer.
        pending.incrementAndGet();
        try {
            byte[] copy = new byte[length];
            buf.getBytes(index, copy);
            worker.execute(() -> {
                try {
                    total.addAndGet(ratio.observe(length, compressedFrameSize(copy), group));
                } finally {
                    pending.decrementAndGet();
                    COPY_BUDGET.release(length);
                }
            });
            ratio.submitted = true;
        } catch (RejectedExecutionException busy) {
            pending.decrementAndGet();
            COPY_BUDGET.release(length);
            count(ratio.estimate(length, group), group);
        }
    }

    private static int compressedFrameSize(byte[] data) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(data);
            deflater.finish();
            byte[] scratch = new byte[8192];
            int body = varIntSize(data.length);
            while (!deflater.finished()) {
                body += deflater.deflate(scratch);
            }
            return body + varIntSize(body);
        } finally {
            deflater.end();
        }
    }

    private static int varIntSize(int value) {
        int bits = Integer.SIZE - Integer.numberOfLeadingZeros(value);
        return Math.max(1, (bits + 6) / 7);
    }
}
