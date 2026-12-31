package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeSession;
import dev.keel.netty.KeelSession;
import dev.keel.netty.NettyTransport;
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
    /** Local packet layout. The decoder receives the exact ranges chosen by the encoder. */
    public enum Format {
        NAMED_NBT, NBT, FIXED_PALETTES, COMPACT, BLOCK_BIOMES, ANVIL, BULK, PALETTED, HEIGHTMAPS, LIGHT_MASKS,
        BITSET_SECTIONS, BITSET_LIGHT
    }

    static final int HEADER = 5 + 2 * Integer.BYTES + Short.BYTES;
    static final int TOKEN_BYTES = Short.BYTES + Integer.BYTES;
    static final int REVISIT = 0x2000;
    static final int LAYERS = 0x1000;
    private static final AttributeKey<ChunkCache> KEY = NettyTransport.key("keel:chunk_cache");
    private static final AttributeKey<Format> FORMAT = NettyTransport.key("keel:chunk_layout");
    private static final AttributeKey<Boolean> LAYERS_DISABLED = NettyTransport.key("keel:layers_disabled");

    /** Per-connection lossless circuit breaker: disable AnvilLayers packing and fall back to ChunkLayout. */
    public static void setLayersDisabled(Channel channel, boolean disabled) {
        channel.attr(LAYERS_DISABLED).set(disabled);
    }

    public static boolean isLayersDisabled(Channel channel) {
        return Boolean.TRUE.equals(channel.attr(LAYERS_DISABLED).get());
    }

    public static volatile long layersPackingFallbacks;

    /** Set before login, so a later TCP upgrade uses the same game layout as QUIC. */
    public static void format(Channel channel, Format format) { channel.attr(FORMAT).set(format); }
    public static Format format(Channel channel) { return channel.attr(FORMAT).get(); }

    private final ChunkStats stats = new ChunkStats();
    private final boolean heightmaps;
    private final boolean extended;
    private ChunkEncoder encoder;
    private AnvilLayers layers;
    private TerrainManifest manifest;
    private TerrainSnapshot snapshot;
    private TerrainStore store;
    private Path directory;
    private String scope;
    private String dimension;

    private ChunkCache(Channel channel) {
        heightmaps = KeelSession.supports(channel, NativeSession.CAPABILITY_HEIGHTMAP);
        extended = KeelSession.supports(channel, NativeSession.CAPABILITY_CHUNK_RETENTION);
    }

    /** Install once on the event loop when the platform's packet pipeline is ready. */
    public static void install(Channel channel, boolean server, String splitter) {
        if (!KeelSession.supports(channel, NativeSession.CAPABILITY_CHUNK_CACHE)) {
            return;
        }
        ChunkCache cache = new ChunkCache(channel);
        if (channel.attr(KEY).setIfAbsent(cache) != null) {
            return;
        }
        boolean regional = KeelSession.supports(channel, NativeSession.CAPABILITY_REGIONAL_OFFERS);
        if (server) {
            cache.manifest = new TerrainManifest(cache.stats, regional);
            channel.pipeline().addAfter(splitter, "keel_manifest", cache.manifest);
        } else {
            cache.snapshot = new TerrainSnapshot(regional);
            channel.pipeline().addAfter(splitter, "keel_chunks",
                    new ChunkDecoder(cache.stats, cache.snapshot, cache.heightmaps, cache.extended, channel.attr(FORMAT).get()));
        }
        channel.closeFuture().addListener(done -> {
            channel.attr(KEY).set(null);
            if (cache.store != null) {
                cache.store.save(cache.snapshot.entries());
            }
        });
    }

    static boolean supportsLayers(Channel channel) {
        return format(channel) == Format.ANVIL && KeelSession.supports(channel, NativeSession.CAPABILITY_ANVIL_LAYERS);
    }

    /** Start disk I/O after login succeeds. A slow disk never holds up the game. */
    public static void startPersistence(Channel channel, Path directory, String scope) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache == null || cache.snapshot == null || cache.store != null) {
            return;
        }
        cache.directory = directory;
        cache.scope = scope;
        cache.snapshot.activate(entries -> cache.announce(channel, entries));
        cache.open(channel, scope);
    }

    /** Minecraft calls this in packet order on login and respawn. */
    public static void dimension(Channel channel, String key) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache == null || cache.store == null || key.equals(cache.dimension)) return;
        // Prefetch the ordinary overworld during configuration, preserving legacy files.
        boolean initial = cache.dimension == null;
        cache.dimension = key;
        if (initial && key.equals("minecraft:overworld")) return;
        if (!initial) cache.store.save(cache.snapshot.entries());
        cache.snapshot.changeDimension();
        cache.open(channel, key.equals("minecraft:overworld") ? cache.scope : cache.scope + "/dimension/" + key);
    }

    private void open(Channel channel, String name) {
        TerrainStore current = new TerrainStore(directory, name);
        store = current;
        if (!snapshot.canOffer()) return;
        current.load(entries -> {
            if (!entries.isEmpty() && channel.isActive()) {
                try {
                    channel.eventLoop().execute(() -> {
                        if (store == current && channel.isActive()) snapshot.load(entries);
                    });
                } catch (RejectedExecutionException ignored) {
                    // The loop stopped while the snapshot was loading.
                }
            }
        });
    }

    private void announce(Channel channel, List<TerrainRange> entries) {
        ChannelHandlerContext ctx = channel.pipeline().context("prepender");
        if (ctx == null) ctx = channel.pipeline().context(ChunkDecoder.class);
        if (ctx == null || !channel.isActive()) {
            return;
        }
        byte[] ids = TerrainManifest.identifiers(entries);
        int length = 5 + ids.length;
        ByteBuf frame = ctx.alloc().buffer(length + 3);
        int value = length;
        while (value >= 128) {
            frame.writeByte(value | 128);
            value >>>= 7;
        }
        frame.writeByte(value);
        frame.writeInt(-1).writeByte(15);
        frame.writeBytes(ids);
        stats.manifest(length);
        ctx.writeAndFlush(frame).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    /** Call only for a serialized clientbound chunk, before the length field is prepended. */
    public static void encode(Channel channel, ByteBuf packet, int skyLayers, int blockLayers, Format format) {
        ChunkCache cache = channel.attr(KEY).get();
        if (cache != null && cache.manifest != null && eligible(packet.readableBytes())) {
            long started = System.nanoTime();
            ChunkLayout layout = null;
            if (!isLayersDisabled(channel)
                    && (format == Format.BULK || (format == Format.ANVIL
                    && KeelSession.supports(channel, NativeSession.CAPABILITY_SINGLE_LAYERS))) && supportsLayers(channel)) {
                try {
                    if (cache.layers == null) cache.layers = new AnvilLayers();
                    layout = format == Format.BULK ? cache.layers.pack(packet) : cache.layers.packSingle(packet);
                } catch (RuntimeException packingFailure) {
                    // Layers packing runs before dictionary mutation; disable it for this channel and use normal layout.
                    setLayersDisabled(channel, true);
                    layersPackingFallbacks++;
                    layout = null;
                }
            }
            if (layout == null) layout = ChunkLayout.parse(packet, skyLayers, blockLayers, format);
            if (layout == null) return;
            if (cache.encoder == null) {
                cache.encoder = new ChunkEncoder(cache.manifest, TerrainHistory.of(channel), cache.heightmaps, cache.extended);
            }
            try {
                cache.encoder.encode(packet, layout, cache.stats);
                cache.stats.transformed(System.nanoTime() - started);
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
