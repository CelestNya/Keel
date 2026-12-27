package dev.keel.netty.chunk;

import dev.keel.netty.NettyTransport;
import dev.keel.netty.chunk.codec.PaletteCodec;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Recent immutable terrain versions, shared by one TCP or QUIC listener.
 * Position is only a search hint. A channel must independently prove that
 * the peer can resolve the selected bytes before sending a patch.
 */
public final class TerrainHistory {
    private static final AttributeKey<TerrainHistory> KEY = NettyTransport.key("keel:terrain_history");
    private static final int BUCKETS = 1024;
    private static final int WAYS = 8;
    private final AtomicReferenceArray<Version[]> buckets = new AtomicReferenceArray<>(BUCKETS);

    public void attach(Channel channel) {
        channel.attr(KEY).set(this);
    }

    public static TerrainHistory of(Channel channel) {
        return channel.attr(KEY).get();
    }

    static final class Version {
        private final long position;
        private final int part;
        final byte[] data;
        private final int grid;
        private volatile byte[] literal;
        private volatile byte[] digest;

        Version(long position, int part, byte[] data, int grid) {
            this.position = position;
            this.part = part;
            this.data = data;
            this.grid = grid;
        }

        byte[] encode(PaletteCodec codec, int offset) {
            if (offset != grid) return codec.encode(data, offset);
            byte[] result = literal;
            if (result == null) {
                // Racing event loops may encode twice, but never wait for another channel.
                result = codec.encode(data, offset);
                if (result == data || data.length + result.length <= ChunkDictionary.BLOCK_SIZE) {
                    literal = result;
                }
            }
            return result;
        }

        // All clients compare the same content identity, but choose their own token.
        byte[] digest() {
            byte[] value = digest;
            if (value == null) digest = value = TerrainStore.digest(data);
            return value;
        }
    }

    /** Per-packet lookup state, never retained by a bucket or a connection. */
    static final class Match {
        Version current;
        byte[] base;
        int shared;
    }

    /** At most 8192 versions of at most 4096 bytes including any spatial literal. */
    void lookup(ChunkLayout layout, int part, ByteBuf packet, int offset, int length, Match match) {
        long position = layout.position();
        int hash = (int) (position >>> 32) * 73856093 ^ (int) position * 19349663 ^ part * 83492791;
        int index = (hash ^ (hash >>> 16)) & (BUCKETS - 1);
        Version[] bucket = buckets.get(index);
        match.current = null;
        match.base = null;
        if (bucket != null) {
            for (Version entry : bucket) {
                if (entry.position != position || entry.part != part) continue;
                if (entry.data.length == length
                        && packet.nioBuffer(offset, length).equals(ByteBuffer.wrap(entry.data))) {
                    match.current = entry;
                    match.shared++;
                } else if (match.base == null) {
                    match.base = entry.data;
                }
                if (match.current != null && match.base != null) return;
            }
        }
        if (match.current == null) {
            byte[] data = new byte[length];
            packet.getBytes(offset, data);
            int keep = bucket == null ? 0 : Math.min(bucket.length, WAYS - 1);
            Version[] updated = new Version[keep + 1];
            match.current = new Version(position, part, data, layout.paletteOffset(part));
            updated[0] = match.current;
            if (keep > 0) {
                System.arraycopy(bucket, 0, updated, 1, keep);
            }
            buckets.set(index, updated);
        }
    }
}
