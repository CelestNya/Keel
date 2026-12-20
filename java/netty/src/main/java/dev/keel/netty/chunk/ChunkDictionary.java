package dev.keel.netty.chunk;

import io.netty.handler.codec.CorruptedFrameException;

/**
 * One FIFO per logical connection. Only literals advance the cursor, so a hit
 * requires no acknowledgement. Slots carry sequence numbers to detect eviction.
 */
final class ChunkDictionary {
    static final int BLOCK_SIZE = 4096;
    static final int SLOTS = 2048;

    static final class Block {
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
    private int next = 1;
    private int retained;

    int nextId() {
        return next;
    }

    int retainedBytes() {
        return retained;
    }

    /** Ownership of the array passes to the dictionary. Return the displaced block, if any. */
    Block insert(byte[] bytes, int hash) {
        int index = next % SLOTS;
        Block previous = slots[index];
        slots[index] = new Block(next, hash, bytes);
        retained += bytes.length - (previous == null ? 0 : previous.bytes.length);
        next = next == Integer.MAX_VALUE ? 1 : next + 1;
        return previous;
    }

    byte[] resolve(int id) {
        Block block = id > 0 ? slots[id % SLOTS] : null;
        if (block == null || block.id != id) {
            throw new CorruptedFrameException("Invalid chunk reference " + id);
        }
        return block.bytes;
    }
}
