package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainRange;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Server-side control record consumed between the length splitter and Minecraft decoder. */
final class TerrainManifest extends MessageToMessageDecoder<ByteBuf> {
    // Wire identifiers only. Snapshot files always verify the full SHA-256 digest.
    static final int ID_BYTES = 16;
    static final int MAX_ENTRIES = 2048;
    private final Map<ByteBuffer, Integer> tokens = new HashMap<>();
    private final ChunkStats stats;
    private final boolean regional;
    private int entries;
    private int offers;

    TerrainManifest(ChunkStats stats) {
        this(stats, false);
    }

    TerrainManifest(ChunkStats stats, boolean regional) {
        this.stats = stats;
        this.regional = regional;
    }

    /** Copy the precomputed lookup IDs in pinned token order. */
    static byte[] identifiers(List<TerrainRange> entries) {
        if (entries.isEmpty() || entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("Invalid terrain offer size");
        }
        ByteBuffer ids = ByteBuffer.allocate(entries.size() * ID_BYTES);
        for (TerrainRange entry : entries) {
            ByteBuffer id = entry.identifier();
            id.limit(ID_BYTES);
            ids.put(id);
        }
        return ids.array();
    }

    int lookup(byte[] data) {
        return lookup(data, null);
    }

    int lookup(byte[] data, TerrainHistory.Version shared) {
        if (tokens.isEmpty()) return 0;
        byte[] digest = shared == null ? TerrainStore.digest(data) : shared.digest();
        return tokens.getOrDefault(ByteBuffer.wrap(digest, 0, ID_BYTES), 0);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        int start = in.readerIndex();
        if (in.readableBytes() < 5 || in.getInt(start) != -1 || in.getByte(start + 4) != 15) {
            out.add(in.retain());
            return;
        }
        in.skipBytes(5);
        int length = in.readableBytes();
        if (offers >= (regional ? 4 : 1) || length == 0 || length % ID_BYTES != 0
                || length > (MAX_ENTRIES - entries) * ID_BYTES) {
            ctx.close();
            throw new CorruptedFrameException("Invalid or repeated terrain manifest");
        }
        stats.manifest(length + 5);
        offers++;
        while (in.isReadable()) {
            byte[] hash = new byte[ID_BYTES];
            in.readBytes(hash);
            tokens.put(ByteBuffer.wrap(hash), -(++entries));
        }
    }
}
