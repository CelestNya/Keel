package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.QuicChannel;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/**
 * Optional clientbound packet transform, below the packet codec and above length framing.
 * A physical QUIC replacement keeps the same channel, dictionary and packet order.
 */
public final class ChunkCache {
    static final int HEADER = 5 + 2 * Integer.BYTES;
    private static final AttributeKey<ChunkCache> KEY = AttributeKey.valueOf("keel:chunk_cache");

    private final ChunkStats stats = new ChunkStats();
    private ChunkEncoder encoder;

    private ChunkCache() {
    }

    /** Install once on the event loop when the platform's packet pipeline is ready. */
    public static void install(Channel channel, boolean server, String splitter) {
        if (!(channel instanceof QuicChannel)
                || !((QuicChannel) channel).supports(NativeSession.CAPABILITY_CHUNK_CACHE)) {
            return;
        }
        ChunkCache cache = new ChunkCache();
        if (channel.attr(KEY).setIfAbsent(cache) != null) {
            return;
        }
        if (!server) {
            channel.pipeline().addAfter(splitter, "keel_chunks", new ChunkDecoder(cache.stats));
        }
        channel.closeFuture().addListener(done -> channel.attr(KEY).set(null));
    }

    /** Call only for a serialized clientbound chunk, before the length field is prepended. */
    public static void encode(Channel channel, ByteBuf packet) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache != null && eligible(packet.readableBytes())) {
            if (cache.encoder == null) {
                cache.encoder = new ChunkEncoder();
            }
            try {
                cache.encoder.encode(packet, cache.stats);
            } catch (RuntimeException error) {
                // A partially advanced dictionary cannot safely serve another packet.
                channel.close();
                throw error;
            }
        }
    }

    public static ChunkStats stats(Channel channel) {
        ChunkCache cache = channel.attr(KEY).get();
        return cache == null ? null : cache.stats;
    }

    static boolean eligible(int size) {
        return size >= 1024 && size <= 512 * 1024;
    }

    static int blocks(int size) {
        return (size + ChunkDictionary.BLOCK_SIZE - 1) / ChunkDictionary.BLOCK_SIZE;
    }
}
