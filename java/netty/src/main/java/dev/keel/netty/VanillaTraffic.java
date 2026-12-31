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
    static final int THRESHOLD = 256;
    private static final int LARGE_PAYLOAD = 8192;
    private static final int MAX_PAYLOAD_RATIOS = 128;
    private static final Semaphore COPY_BUDGET = new Semaphore(4 << 20);
    // A login burst must not take all the queue slots or copies needed by ordinary play.
    private static final Semaphore PAYLOAD_BUDGET = new Semaphore(16 << 20);
    private static final Executor WORKER = sampler("Keel vanilla traffic sampler");
    private static final Executor PAYLOAD_WORKER = sampler("Keel vanilla payload sampler");

    private static Executor sampler(String name) {
        return new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128), task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private final class Ratio {
        private int packets;
        private int sampleIndex;
        private boolean submitted;
        private volatile double value;
        private long waitingBytes;
        private int waitingFrames;
        private Map<AtomicLong, Long> waitingBatches;

        // Event loop only. Randomize within each group to avoid following a periodic packet pattern.
        boolean shouldSample(boolean chunk) {
            int index = packets++ - 2;
            if (index < 0) return true;
            // Weight the first terrain batches more heavily without doubling steady-state work.
            int stride = chunk && index < 256 ? 2 : 8;
            if (index % stride == 0) sampleIndex = ThreadLocalRandom.current().nextInt(stride);
            return index % stride == sampleIndex;
        }

        Semaphore reserve(String type, int length) {
            if ("custom_payload".equals(type) && length >= LARGE_PAYLOAD) {
                // Even equal-sized fragments of the same message can compress very differently.
                if (PAYLOAD_BUDGET.tryAcquire(length)) return PAYLOAD_BUDGET;
                // Try the ordinary queue once for a channel/size with no estimate yet.
                if (submitted) return null;
            } else if (!shouldSample("level_chunk_with_light".equals(type))) {
                return null;
            }
            return COPY_BUDGET.tryAcquire(length) ? COPY_BUDGET : null;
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
    private final Map<String, Ratio> payloadRatios = new HashMap<>();
    private final Ratio[] otherPayloads = new Ratio[Integer.SIZE];
    private final AtomicLong total = new AtomicLong();
    private final AtomicInteger pending = new AtomicInteger();
    private final Executor worker;
    private final Executor payloadWorker;
    private final VanillaSegments segments;
    private boolean compression;

    VanillaTraffic() {
        this(WORKER, PAYLOAD_WORKER, null);
    }

    VanillaTraffic(Executor worker) {
        this(worker, null);
    }

    VanillaTraffic(VanillaSegments segments) {
        this(WORKER, PAYLOAD_WORKER, segments);
    }

    VanillaTraffic(Executor worker, VanillaSegments segments) {
        this(worker, worker, segments);
    }

    private VanillaTraffic(Executor worker, Executor payloadWorker, VanillaSegments segments) {
        this.worker = worker;
        this.payloadWorker = payloadWorker;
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
        record(type, buf, index, length, null);
    }

    private Ratio payloadRatio(String channel, int length) {
        // Split by powers of two even for unrecognized channels. A tiny control message
        // is a poor predictor of a multi-megabyte registry fragment on the same channel.
        int bucket = Integer.numberOfLeadingZeros(length);
        if (channel != null) {
            String key = bucket + ":" + channel;
            Ratio ratio = payloadRatios.get(key);
            if (ratio != null) return ratio;
            if (payloadRatios.size() < MAX_PAYLOAD_RATIOS) {
                ratio = new Ratio();
                payloadRatios.put(key, ratio);
                return ratio;
            }
        }
        if (otherPayloads[bucket] == null) otherPayloads[bucket] = new Ratio();
        return otherPayloads[bucket];
    }

    void record(String type, ByteBuf buf, int index, int length, String channel) {
        AtomicLong group = segments == null ? null : segments.begin(type);
        if (!compression || length < THRESHOLD) {
            int body = length + (compression ? 1 : 0);
            count(body + varIntSize(body), group);
            return;
        }

        Ratio ratio = "custom_payload".equals(type) ? payloadRatio(channel, length)
                : ratios.computeIfAbsent(type, key -> new Ratio());
        Semaphore budget = ratio.reserve(type, length);
        if (budget == null) {
            count(ratio.estimate(length, group), group);
            return;
        }
        // Only samples need a copy and a queue slot. Never retain a Netty buffer.
        boolean accepted = false;
        pending.incrementAndGet();
        try {
            byte[] copy = new byte[length];
            buf.getBytes(index, copy);
            (budget == PAYLOAD_BUDGET ? payloadWorker : worker).execute(() -> {
                try {
                    total.addAndGet(ratio.observe(length, compressedFrameSize(copy), group));
                } finally {
                    pending.decrementAndGet();
                    budget.release(length);
                }
            });
            accepted = true;
            ratio.submitted = true;
        } catch (RejectedExecutionException busy) {
            count(ratio.estimate(length, group), group);
        } finally {
            if (!accepted) {
                pending.decrementAndGet();
                budget.release(length);
            }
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
