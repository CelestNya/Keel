package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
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

    private static final class Block {
        final int id;
        final int hash;
        final byte[] bytes;

        Block(int id, int hash, byte[] bytes) {
            this.id = id;
            this.hash = hash;
            this.bytes = bytes;
        }
    }

    private final Block[] slots = new Block[SLOTS];
    private final Map<Integer, Block> index = new HashMap<>();
    private final CRC32 hash = new CRC32();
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
        hash.reset();
        hash.update(bytes);
        int key = (int) hash.getValue();
        Block candidate = index.get(key);
        if (candidate != null && Arrays.equals(bytes, candidate.bytes)) {
            return candidate.id;
        }
        if (insertOnMiss) {
            index.put(key, insert(bytes, key));
        }
        return 0;
    }

    void acceptLiteral(byte[] bytes) {
        insert(bytes, 0);
    }

    private Block insert(byte[] bytes, int key) {
        while (slots[next % SLOTS] != null || retained + bytes.length > limit) {
            Block old = slots[oldest % SLOTS];
            slots[oldest % SLOTS] = null;
            oldest = advance(oldest);
            retained -= old.bytes.length;
            index.remove(old.hash, old);
        }
        Block block = new Block(next, key, bytes);
        slots[next % SLOTS] = block;
        next = advance(next);
        retained += bytes.length;
        return block;
    }

    private static int advance(int id) {
        return id == Integer.MAX_VALUE ? 1 : id + 1;
    }

    byte[] resolve(int id) {
        Block block = id > 0 ? slots[id % SLOTS] : null;
        if (block == null || block.id != id) {
            throw new CorruptedFrameException("Invalid chunk reference " + id);
        }
        return block.bytes;
    }
}
