package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.Arrays;
import java.util.zip.CRC32;

/** Deterministic FIFO. Small sections consume slots, large ones consume the byte budget first. */
final class ChunkDictionary {
    static final int BLOCK_SIZE = TerrainStore.MAX_BYTES;
    static final int SLOTS = 8192;
    static final int BYTE_LIMIT = 8 << 20;
    static final int EXTENDED_LIMIT = 10 << 20;
    private final int limit;

    ChunkDictionary(boolean extended) {
        limit = extended ? EXTENDED_LIMIT : BYTE_LIMIT;
    }

    // The decoder resolves IDs directly and never needs a hash table. On the
    // sender, a bucket starts with the newest ID and follows older live IDs.
    private static final int INITIAL = 256;
    // Four live entries per bucket on average at capacity. The probe bound still
    // limits collision work, and only the sender uses this index.
    private static final int BUCKETS = SLOTS / 4;

    private static final class Index {
        final int[] heads = new int[BUCKETS];
        short[] previous = new short[INITIAL];
        int[] keys = new int[INITIAL];
        final CRC32 hash = new CRC32();
    }

    private byte[][] slots = new byte[INITIAL][];
    private Index index;
    private int next = 1;
    private int oldest = 1;
    private int retained;

    int retainedBytes() {
        return retained;
    }

    /** A patch may reference only a still-live, byte-identical session entry. */
    int lookup(byte[] bytes) {
        return find(bytes, false);
    }

    /** Sender only. A hash collision can cost a miss but never selects different bytes. */
    int intern(byte[] bytes) {
        return find(bytes, true);
    }

    private int find(byte[] bytes, boolean insertOnMiss) {
        if (index == null) {
            index = new Index();
            resizeIndex();
        }
        index.hash.reset();
        index.hash.update(bytes);
        int key = (int) index.hash.getValue();
        int bucket = (key ^ (key >>> 16)) & (BUCKETS - 1);
        int id = index.heads[bucket];
        // FIFO eviction invalidates the entire older tail. No unlink or tombstones.
        // Cap collision work even for pathological input. A miss only costs a literal.
        for (int probes = 0; probes < 16 && live(id); probes++) {
            int slot = id % SLOTS;
            if (index.keys[slot] == key) {
                if (Arrays.equals(bytes, slots[slot])) return id;
                break;
            }
            int distance = index.previous[slot];
            if (distance == 0) break;
            id -= distance;
        }
        if (insertOnMiss) {
            ensureSlot();
            int slot = next % SLOTS;
            index.keys[slot] = key;
            // Heads reset on ID wrap. Only distances within one FIFO can be live.
            int distance = next - index.heads[bucket];
            index.previous[slot] = (short) (distance < SLOTS ? distance : 0);
            index.heads[bucket] = next;
            acceptLiteral(bytes);
        }
        return 0;
    }

    void acceptLiteral(byte[] bytes) {
        ensureSlot();
        while (slots[next % SLOTS] != null || retained + bytes.length > limit) {
            int slot = oldest % SLOTS;
            retained -= slots[slot].length;
            slots[slot] = null;
            oldest = advance(oldest);
        }
        slots[next % SLOTS] = bytes;
        next = advance(next);
        if (next == 1 && index != null) Arrays.fill(index.heads, 0);
        retained += bytes.length;
    }

    // Keep the wire slot and bucket numbers fixed. Before the first wrap, unused
    // tails need no storage, even when the byte budget evicts an early entry.
    private void ensureSlot() {
        if (next != slots.length || slots.length == SLOTS) return;
        slots = Arrays.copyOf(slots, slots.length * 2);
        if (index != null) resizeIndex();
    }

    private void resizeIndex() {
        if (index.keys.length == slots.length) return;
        index.previous = Arrays.copyOf(index.previous, slots.length);
        index.keys = Arrays.copyOf(index.keys, slots.length);
    }

    private static int advance(int id) {
        return id == Integer.MAX_VALUE ? 1 : id + 1;
    }

    // Eviction always removes a prefix. The live interval uniquely identifies each
    // slot, including the short interval straddling Integer.MAX_VALUE -> 1.
    private boolean live(int id) {
        return id > 0 && (oldest <= next ? id >= oldest && id < next : id >= oldest || id < next);
    }

    byte[] resolve(int id) {
        if (!live(id)) {
            throw new CorruptedFrameException("Invalid chunk reference " + id);
        }
        return slots[id % SLOTS];
    }
}
