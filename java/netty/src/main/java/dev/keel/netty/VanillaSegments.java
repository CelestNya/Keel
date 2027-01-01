package dev.keel.netty;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Reconstruct vanilla writes from Minecraft frames, before Keel's transport batching. */
final class VanillaSegments {
    private static final long TICK_GAP = TimeUnit.MILLISECONDS.toNanos(10);
    private final int mss;
    private final AtomicLong data = new AtomicLong();
    private boolean tickBatches, bundle, chunks;
    private AtomicLong batch;
    private long previous;

    VanillaSegments(int mss) { this.mss = mss; }

    void enableTickBatches() { tickBatches = true; }

    long count() { return data.get(); }

    // Called in Minecraft packet order. A null batch is a standalone
    // writeAndFlush, the common case before 1.20.2 and for client uploads.
    AtomicLong begin(String type) {
        return begin(type, tickBatches ? System.nanoTime() : 0);
    }

    AtomicLong begin(String type, long now) {
        boolean delimiter = "bundle_delimiter".equals(type);
        if (bundle || chunks) {
            AtomicLong current = batch;
            if (delimiter) bundle = !bundle;
            if ("chunk_batch_finished".equals(type)) chunks = false;
            if (!bundle && !chunks) batch = null;
            return current;
        }
        if (delimiter || "chunk_batch_start".equals(type)) {
            bundle = delimiter;
            chunks = !delimiter;
            batch = new AtomicLong();
        } else if (tickBatches && worldUpdate(type)) {
            // Since 1.20.2 the server suspends flushing during world ticks.
            // Only infer runs for periodic updates without explicit delimiters.
            if (batch == null || now - previous >= TICK_GAP) batch = new AtomicLong();
            previous = now;
        } else {
            batch = null;
        }
        return batch;
    }

    private static boolean worldUpdate(String type) {
        switch (type) {
            case "move_entity_pos":
            case "move_entity_pos_rot":
            case "move_entity_rot":
            case "set_entity_motion":
            case "set_entity_data":
            case "rotate_head":
            case "teleport_entity":
            case "entity_position_sync":
            case "block_update":
            case "section_blocks_update":
            case "block_entity_data":
            case "light_update":
            case "set_time":
                return true;
            default:
                return false;
        }
    }

    // A sampled zlib frame can finish after later batches. Charge only
    // newly occupied segments to the batch selected before sampling.
    void add(AtomicLong group, long bytes, int frames) {
        if (bytes <= 0) return;
        if (group == null && frames == 1) {
            data.addAndGet(segments(bytes));
        } else if (group == null) {
            // Before the first ratio is available the sampler retains only
            // aggregate lengths. Preserve the number of independent writes.
            long average = bytes / frames;
            long larger = bytes % frames;
            data.addAndGet(segments(average) * (frames - larger) + segments(average + 1) * larger);
        } else {
            long before = group.getAndAdd(bytes);
            long extra = segments(before + bytes) - segments(before);
            if (extra != 0) data.addAndGet(extra);
        }
    }

    private long segments(long bytes) { return (bytes + mss - 1) / mss; }
}
