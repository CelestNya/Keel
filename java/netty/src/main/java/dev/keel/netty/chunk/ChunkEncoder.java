package dev.keel.netty.chunk;

import io.netty.buffer.ByteBuf;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32;

import static dev.keel.netty.chunk.ChunkDictionary.BLOCK_SIZE;

/** Server-side lookup index. Hash collisions can cost a miss but never select different bytes. */
final class ChunkEncoder {
    private final ChunkDictionary dictionary = new ChunkDictionary();
    private final Map<Integer, Integer> index = new HashMap<>();
    private final CRC32 hash = new CRC32();
    private final CRC32 checksum = new CRC32();

    void encode(ByteBuf packet, ChunkStats stats) {
        int size = packet.readableBytes();
        if (!ChunkCache.eligible(size)) {
            return;
        }
        int count = ChunkCache.blocks(size);
        int start = packet.readerIndex();
        // Collect immutable literals first, then overwrite the packet in place.
        // No cached array aliases Netty's pooled buffers.
        byte[][] literals = new byte[count][];
        int[] tokens = new int[count];
        checksum.reset();
        int hits = 0;
        int encoded = ChunkCache.HEADER + count * Integer.BYTES;
        for (int i = 0; i < count; i++) {
            int offset = i * BLOCK_SIZE;
            byte[] bytes = new byte[Math.min(BLOCK_SIZE, size - offset)];
            packet.getBytes(start + offset, bytes);
            checksum.update(bytes);
            tokens[i] = intern(bytes);
            if (tokens[i] == 0) {
                literals[i] = bytes;
                encoded += bytes.length;
            } else {
                hits++;
            }
        }
        packet.writerIndex(start).ensureWritable(encoded);
        packet.writeInt(-1).writeByte(0x0f).writeInt(size).writeInt((int) checksum.getValue());
        for (int token : tokens) {
            packet.writeInt(token);
        }
        for (byte[] literal : literals) {
            if (literal != null) {
                packet.writeBytes(literal);
            }
        }
        stats.record(count, hits, size - encoded, dictionary.retainedBytes());
    }

    private int intern(byte[] bytes) {
        hash.reset();
        hash.update(bytes);
        int key = (int) hash.getValue();
        Integer candidate = index.get(key);
        if (candidate != null && Arrays.equals(bytes, dictionary.resolve(candidate))) {
            return candidate;
        }
        int id = dictionary.nextId();
        ChunkDictionary.Block old = dictionary.insert(bytes, key);
        if (old != null) {
            index.remove(old.hash, old.id);
        }
        index.put(key, id);
        return 0;
    }
}
