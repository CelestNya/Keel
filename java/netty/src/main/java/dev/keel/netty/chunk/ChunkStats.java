package dev.keel.netty.chunk;

/** One event-loop writer. Readers on other threads may observe slightly stale counters. */
public final class ChunkStats {
    // Consumed synchronously by the packet observer on this event loop.
    int originalAnvilSize;

    public int originalAnvilSize() { return originalAnvilSize; }

    private volatile long packets;
    private volatile long blocks;
    private volatile long hits;
    private volatile long persistentHits;
    private volatile long deltas;
    private volatile long saved;
    private volatile int retained;
    private volatile int manifestBytes;
    private volatile long transformNanos;
    private volatile long peakTransformNanos;
    private volatile long sharedRanges;

    void transformed(long nanos) {
        transformNanos += nanos;
        peakTransformNanos = Math.max(peakTransformNanos, nanos);
    }

    void shared(int count) { sharedRanges += count; }
    public long sharedRanges() { return sharedRanges; }
    public long transformNanos() { return transformNanos; }
    public long peakTransformNanos() { return peakTransformNanos; }

    void record(int count, int references, int persistent, int patches, int delta, int bytes) {
        blocks += count;
        hits += references;
        persistentHits += persistent;
        deltas += patches;
        saved += delta;
        retained = bytes;
        packets++;
    }

    void manifest(int length) {
        manifestBytes += length;
    }

    /** Uplink control bytes before length framing and zstd. */
    public int manifestBytes() {
        return manifestBytes;
    }

    public long packets() {
        return packets;
    }

    public long blocks() {
        return blocks;
    }

    public long hits() {
        return hits;
    }

    /** Subset of hits resolved against the previous login's snapshot. */
    public long persistentHits() {
        return persistentHits;
    }

    /** Sparse patches, counted separately from exact references. */
    public long deltas() {
        return deltas;
    }

    /** Net reduction before length framing and zstd. Can be negative for cold caches. */
    public long savedBytes() {
        return saved;
    }

    /** Payload storage only, excluding the index and object headers. */
    public int retainedBytes() {
        return retained;
    }
}
