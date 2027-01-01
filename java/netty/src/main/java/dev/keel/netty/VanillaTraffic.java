package dev.keel.netty;

import io.netty.buffer.ByteBuf;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
    private static final int FAST_SYNC_BYTES = 64 << 10;
    private static final int LARGE_PAYLOAD = 8192;
    private static final int MAX_PAYLOAD_RATIOS = 128;
    private static final Semaphore COPY_BUDGET = new Semaphore(4 << 20);
    // A login burst must not take all the queue slots or copies needed by ordinary play.
    private static final Semaphore PAYLOAD_BUDGET = new Semaphore(16 << 20);
    private static final Executor WORKER = sampler("Keel vanilla traffic sampler", 512);
    private static final Executor PAYLOAD_WORKER = sampler("Keel vanilla payload sampler", 256);

    private static Executor sampler(String name, int capacity) {
        FrameSizes sizes = new FrameSizes(capacity);
        return new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128),
                task -> new SamplerThread(task, name, sizes));
    }

    /** Each single-threaded worker owns a separate cache for one compression level. */
    private static final class FrameSizes {
        private final int capacity;
        FrameSizes(int capacity) { this.capacity = capacity; }

        private final Map<ByteBuffer, Integer> sizes = new LinkedHashMap<ByteBuffer, Integer>(256, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<ByteBuffer, Integer> eldest) {
                return size() > capacity;
            }
        };
        private MessageDigest digest;

        ByteBuffer key(byte[] data) {
            if (digest == null) {
                try {
                    digest = MessageDigest.getInstance("SHA-256");
                } catch (NoSuchAlgorithmException unavailable) {
                    return null;
                }
            }
            return ByteBuffer.wrap(digest.digest(data));
        }
    }

    private static final class SamplerThread extends Thread {
        private final FrameSizes sizes;
        private Deflater deflater;
        private byte[] scratch;

        SamplerThread(Runnable target, String name, FrameSizes sizes) {
            super(target, name);
            this.sizes = sizes;
            setDaemon(true);
        }

        @Override public void run() {
            scratch = new byte[8192];
            deflater = new Deflater();
            try {
                super.run();
            } finally {
                deflater.end();
            }
        }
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
    private final PayloadRatios payloadRatios = new PayloadRatios();
    private final AtomicLong total = new AtomicLong();
    private final AtomicInteger pending = new AtomicInteger();
    private final Executor worker;
    private final Executor payloadWorker;
    private final VanillaSegments segments;
    private final boolean serverOutbound;
    private boolean compression;
    private boolean initialSync;
    private long syncStart;
    private PayloadRatios syncRatios;

    VanillaTraffic() {
        this(WORKER, PAYLOAD_WORKER, null, false);
    }

    VanillaTraffic(Executor worker) {
        this(worker, null);
    }

    VanillaTraffic(VanillaSegments segments) {
        this(segments, false);
    }

    VanillaTraffic(VanillaSegments segments, boolean serverOutbound) {
        this(WORKER, PAYLOAD_WORKER, segments, serverOutbound);
    }

    VanillaTraffic(Executor worker, VanillaSegments segments) {
        this(worker, worker, segments, false);
    }

    private VanillaTraffic(Executor worker, Executor payloadWorker, VanillaSegments segments, boolean serverOutbound) {
        this.worker = worker;
        this.payloadWorker = payloadWorker;
        this.segments = segments;
        this.serverOutbound = serverOutbound;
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
            initialSync = true;
            syncStart = System.nanoTime();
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

    private final class PayloadRatios {
        private final Map<String, Ratio> channels = new HashMap<>();
        private final Ratio[] otherPayloads = new Ratio[Integer.SIZE];

        Ratio get(String channel, int length) {
            // Split by powers of two even for unrecognized channels. A tiny control message
            // is a poor predictor of a multi-megabyte registry fragment on the same channel.
            int bucket = Integer.numberOfLeadingZeros(length);
            if (channel != null) {
                String key = bucket + ":" + channel;
                Ratio ratio = channels.get(key);
                if (ratio != null) return ratio;
                if (channels.size() < MAX_PAYLOAD_RATIOS) {
                    ratio = new Ratio();
                    channels.put(key, ratio);
                    return ratio;
                }
            }
            if (otherPayloads[bucket] == null) otherPayloads[bucket] = new Ratio();
            return otherPayloads[bucket];
        }
    }

    void record(String type, ByteBuf buf, int index, int length, String channel) {
        if (initialSync && ("level_chunk_with_light".equals(type) || "bulk_chunk".equals(type)
                || System.nanoTime() - syncStart >= TimeUnit.SECONDS.toNanos(30))) {
            initialSync = false;
            syncRatios = null;
        }
        AtomicLong group = segments == null ? null : segments.begin(type);
        if (!compression || length < THRESHOLD) {
            int body = length + (compression ? 1 : 0);
            count(body + varIntSize(body), group);
            return;
        }

        boolean payload = "custom_payload".equals(type);
        boolean fast = initialSync && payload && length >= FAST_SYNC_BYTES;
        // Keep late sync results separate from the default compression ratios used during play.
        if (fast && syncRatios == null) syncRatios = new PayloadRatios();
        Ratio ratio = payload ? (fast ? syncRatios : payloadRatios).get(channel, length)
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
            // Only the payload worker caches level 5. Its overflow can run on the terrain worker.
            boolean cacheable = budget == PAYLOAD_BUDGET ? fast
                    : serverOutbound && "level_chunk_with_light".equals(type);
            (budget == PAYLOAD_BUDGET ? payloadWorker : worker).execute(() -> {
                try {
                    total.addAndGet(ratio.observe(length, compressedFrameSize(copy, fast, cacheable), group));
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

    private static int compressedFrameSize(byte[] data, boolean fast, boolean cacheable) {
        Thread current = Thread.currentThread();
        SamplerThread sampler = current instanceof SamplerThread ? (SamplerThread) current : null;
        FrameSizes cache = cacheable && sampler != null ? sampler.sizes : null;
        ByteBuffer key = cache == null ? null : cache.key(data);
        if (key != null) {
            Integer bytes = cache.sizes.get(key);
            if (bytes != null) return bytes;
        }
        Deflater deflater = sampler == null ? new Deflater() : sampler.deflater;
        try {
            deflater.setLevel(fast ? 5 : Deflater.DEFAULT_COMPRESSION);
            deflater.setInput(data);
            deflater.finish();
            byte[] scratch = sampler == null ? new byte[8192] : sampler.scratch;
            int body = varIntSize(data.length);
            while (!deflater.finished()) {
                body += deflater.deflate(scratch);
            }
            int framed = body + varIntSize(body);
            if (key != null) cache.sizes.put(key, framed);
            return framed;
        } finally {
            // Reset even on failure. Each frame starts with an empty dictionary.
            if (sampler == null) deflater.end();
            else deflater.reset();
        }
    }

    private static int varIntSize(int value) {
        int bits = Integer.SIZE - Integer.numberOfLeadingZeros(value);
        return Math.max(1, (bits + 6) / 7);
    }
}
