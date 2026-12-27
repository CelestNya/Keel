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

    private static final class Ratio {
        private int packets;
        private int sampleIndex;
        private boolean submitted;
        private volatile double value;
        private long waitingBytes;

        // Event loop only. Randomize within each group to avoid following a periodic packet pattern.
        boolean shouldSample() {
            int index = packets++ - 2;
            if (index < 0) return true;
            if (index % 8 == 0) sampleIndex = ThreadLocalRandom.current().nextInt(8);
            return index % 8 == sampleIndex;
        }

        long estimate(int length) {
            if (!submitted) return length;
            if (value == 0) {
                // Keep just a byte count until the first compressed sample is available.
                synchronized (this) {
                    if (value == 0) {
                        waitingBytes += length;
                        return 0;
                    }
                }
            }
            return Math.round(length * value);
        }

        synchronized long observe(int length, int framed) {
            double observed = (double) framed / length;
            value = value == 0 ? observed : 0.75 * value + 0.25 * observed;
            long estimated = Math.round(waitingBytes * value);
            waitingBytes = 0;
            return framed + estimated;
        }
    }

    private final Map<String, Ratio> ratios = new HashMap<>();
    private final AtomicLong total = new AtomicLong();
    private final AtomicInteger pending = new AtomicInteger();
    private final Executor worker;
    private boolean compression;

    VanillaTraffic() {
        this(WORKER);
    }

    VanillaTraffic(Executor worker) {
        this.worker = worker;
    }

    long bytes() {
        return total.get();
    }

    boolean pending() { return pending.get() != 0; }

    boolean compressed() { return compression; }

    void enableCompression(boolean clientbound) {
        if (!compression && clientbound) {
            // Vanilla sends the threshold just before login success. Keel suppresses that packet.
            total.addAndGet(4);
        }
        compression = true;
    }

    void record(String type, ByteBuf buf, int index, int length) {
        if (!compression || length < 256) {
            int body = length + (compression ? 1 : 0);
            total.addAndGet(body + varIntSize(body));
            return;
        }

        Ratio ratio = ratios.computeIfAbsent(type, key -> new Ratio());
        if (!ratio.shouldSample() || !COPY_BUDGET.tryAcquire(length)) {
            total.addAndGet(ratio.estimate(length));
            return;
        }
        // Only samples need a copy and a queue slot. Never retain a Netty buffer.
        pending.incrementAndGet();
        try {
            byte[] copy = new byte[length];
            buf.getBytes(index, copy);
            worker.execute(() -> {
                try {
                    total.addAndGet(ratio.observe(length, compressedFrameSize(copy)));
                } finally {
                    pending.decrementAndGet();
                    COPY_BUDGET.release(length);
                }
            });
            ratio.submitted = true;
        } catch (RejectedExecutionException busy) {
            pending.decrementAndGet();
            COPY_BUDGET.release(length);
            total.addAndGet(ratio.estimate(length));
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
