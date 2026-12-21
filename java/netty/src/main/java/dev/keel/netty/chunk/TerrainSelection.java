package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import dev.keel.netty.chunk.storage.TerrainStore;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Select ranges for the next login without running a second compressor on the event loop. */
final class TerrainSelection {
    private static final int MIN_VARIETY = 16;
    private static final int MAX_VARIETY = 256;
    private static final int VARIETY_WEIGHT = 16;

    private static final class Entry {
        final ByteBuffer key;
        final TerrainRange range;
        final long seen;
        final long rank;

        Entry(TerrainRange range, long seen, long rank) {
            this.key = range.identifier();
            this.range = range;
            this.seen = seen;
            this.rank = rank;
        }
    }

    private final long[] bitmap = new long[16];
    private final Map<ByteBuffer, Entry> byDigest = new HashMap<>();
    private final TreeSet<Entry> byRank = new TreeSet<>(Comparator
            .comparingLong((Entry e) -> e.rank).thenComparingLong(e -> e.seen));
    private long sequence;

    void remember(TerrainCell cell, byte[] data) {
        int variety = variety(data);
        if (variety < MIN_VARIETY) {
            return;
        }
        // A large, varied range earns up to 4096 observations of extra lifetime.
        // A repeated observation refreshes recency without multiplying its weight.
        long seen = ++sequence;
        long rank = seen + (long) variety * VARIETY_WEIGHT;
        if (byRank.size() == TerrainStore.LIMIT && rank < byRank.first().rank) {
            return;
        }
        Entry entry = new Entry(new TerrainRange(cell, data), seen, rank);
        Entry previous = byDigest.put(entry.key, entry);
        if (previous != null) {
            byRank.remove(previous);
        }
        byRank.add(entry);
        if (byRank.size() > TerrainStore.LIMIT) {
            byDigest.remove(byRank.pollFirst().key);
        }
    }

    List<TerrainRange> entries() {
        List<TerrainRange> result = new ArrayList<>(byRank.size());
        for (Entry entry : byRank) {
            result.add(entry.range);
        }
        return result;
    }

    // Count occupied buckets of four-byte words. Collisions affect admission only.
    private int variety(byte[] data) {
        Arrays.fill(bitmap, 0L);
        int count = 0;
        for (int i = 0; i + 3 < data.length; i += 4) {
            int bucket = (31 * data[i] + 7 * data[i + 1] + 13 * data[i + 2] + data[i + 3]) & 1023;
            int word = bucket >>> 6;
            long bit = 1L << (bucket & 63);
            if ((bitmap[word] & bit) == 0) {
                bitmap[word] |= bit;
                if (++count == MAX_VARIETY) {
                    break;
                }
            }
        }
        return count;
    }
}
