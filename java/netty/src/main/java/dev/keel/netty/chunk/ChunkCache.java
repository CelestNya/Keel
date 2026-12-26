package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.QuicChannel;
import dev.keel.netty.chunk.storage.TerrainRange;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.AttributeKey;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

/**
 * Optional clientbound packet transform, below the packet codec and above length framing.
 * A physical QUIC replacement keeps the same channel, dictionary and packet order.
 */
public final class ChunkCache {
    static final int HEADER = 5 + 2 * Integer.BYTES + Short.BYTES;
    static final int TOKEN_BYTES = Short.BYTES + Integer.BYTES;
    private static final AttributeKey<ChunkCache> KEY = AttributeKey.valueOf("keel:chunk_cache");

    private final ChunkStats stats = new ChunkStats();
    private final boolean heightmaps;
    private ChunkEncoder encoder;
    private TerrainManifest manifest;
    private TerrainSnapshot snapshot;
    private TerrainStore store;

    private ChunkCache(QuicChannel channel) {
        heightmaps = channel.supports(NativeSession.CAPABILITY_HEIGHTMAP);
    }

    /** Install once on the event loop when the platform's packet pipeline is ready. */
    public static void install(Channel channel, boolean server, String splitter) {
        if (!(channel instanceof QuicChannel)
                || !((QuicChannel) channel).supports(NativeSession.CAPABILITY_CHUNK_CACHE)) {
            return;
        }
        ChunkCache cache = new ChunkCache((QuicChannel) channel);
        if (channel.attr(KEY).setIfAbsent(cache) != null) {
            return;
        }
        if (server) {
            cache.manifest = new TerrainManifest(cache.stats);
            channel.pipeline().addAfter(splitter, "keel_manifest", cache.manifest);
        } else {
            cache.snapshot = new TerrainSnapshot();
            channel.pipeline().addAfter(splitter, "keel_chunks",
                    new ChunkDecoder(cache.stats, cache.snapshot, cache.heightmaps));
        }
        channel.closeFuture().addListener(done -> {
            channel.attr(KEY).set(null);
            if (cache.store != null) {
                cache.store.save(cache.snapshot.entries());
            }
        });
    }

    /** Start disk I/O after login succeeds. A slow disk never holds up the game. */
    public static void startPersistence(Channel channel, Path directory, String scope) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache == null || cache.snapshot == null || cache.store != null) {
            return;
        }
        cache.snapshot.activate(entries -> cache.announce(channel, entries));
        cache.store = new TerrainStore(directory, scope);
        cache.store.load(entries -> {
            if (!entries.isEmpty() && channel.isActive()) {
                try {
                    channel.eventLoop().execute(() -> cache.snapshot.load(entries));
                } catch (RejectedExecutionException ignored) {
                    // The loop stopped while the snapshot was loading.
                }
            }
        });
    }

    private void announce(Channel channel, List<TerrainRange> entries) {
        ChannelHandlerContext ctx = channel.pipeline().context(ChunkDecoder.class);
        if (ctx == null || !channel.isActive()) {
            return;
        }
        // Write from the splitter side of the pipeline, below the packet encoder.
        byte[] ids = TerrainManifest.identifiers(entries);
        int length = 5 + ids.length;
        ByteBuf frame = ctx.alloc().buffer(length + 3);
        int value = length;
        while (value >= 128) {
            frame.writeByte(value | 128);
            value >>>= 7;
        }
        frame.writeByte(value).writeInt(-1).writeByte(15);
        frame.writeBytes(ids);
        stats.manifest(length);
        ctx.writeAndFlush(frame).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    /** Call only for a serialized clientbound chunk, before the length field is prepended. */
    public static void encode(Channel channel, ByteBuf packet, int skyLayers, int blockLayers, boolean compact) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache != null && cache.manifest != null && eligible(packet.readableBytes())) {
            ChunkLayout layout = ChunkLayout.parse(packet, skyLayers, blockLayers, compact);
            if (layout == null) {
                return;
            }
            if (cache.encoder == null) {
                cache.encoder = new ChunkEncoder(cache.manifest, TerrainHistory.of(channel), cache.heightmaps);
            }
            try {
                cache.encoder.encode(packet, layout, cache.stats);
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
}
