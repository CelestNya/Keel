package dev.keel.netty.chunk;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Recent immutable terrain versions, shared by one TCP or QUIC listener.
 * Position is only a search hint. A channel must independently prove that
 * the peer can resolve the selected bytes before sending a patch.
 */
public final class TerrainHistory {
    private static final AttributeKey<TerrainHistory> KEY = AttributeKey.valueOf("keel:terrain_history");
    private static final int BUCKETS = 1024;
    private static final int WAYS = 8;
    private final AtomicReferenceArray<Version[]> buckets = new AtomicReferenceArray<>(BUCKETS);

    public void attach(Channel channel) {
        channel.attr(KEY).set(this);
    }

    public static TerrainHistory of(Channel channel) {
        return channel.attr(KEY).get();
    }

    private static final class Version {
        final long position;
        final int part;
        final byte[] data;

        Version(long position, int part, byte[] data) {
            this.position = position;
            this.part = part;
            this.data = data;
        }

        boolean matches(long position, int part) {
            return this.position == position && this.part == part;
        }
    }

    /** At most 8192 payloads of at most 4096 bytes. Races can only cost a miss. */
    byte[] previous(long position, int part, byte[] data) {
        int hash = (int) (position >>> 32) * 73856093 ^ (int) position * 19349663 ^ part * 83492791;
        int index = (hash ^ (hash >>> 16)) & (BUCKETS - 1);
        Version[] bucket = buckets.get(index);
        byte[] base = null;
        boolean present = false;
        if (bucket != null) {
            for (Version entry : bucket) {
                if (entry.matches(position, part)) {
                    if (Arrays.equals(entry.data, data)) {
                        present = true;
                    } else if (base == null) {
                        base = entry.data;
                    }
                }
            }
        }
        if (!present) {
            int keep = bucket == null ? 0 : Math.min(bucket.length, WAYS - 1);
            Version[] updated = new Version[keep + 1];
            updated[0] = new Version(position, part, data);
            if (keep > 0) {
                System.arraycopy(bucket, 0, updated, 1, keep);
            }
            buckets.set(index, updated);
        }
        return base;
    }
}
