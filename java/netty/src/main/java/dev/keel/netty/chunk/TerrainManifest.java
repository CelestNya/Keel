package dev.keel.netty.chunk;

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
    private final Map<ByteBuffer, Integer> tokens = new HashMap<>();

    int lookup(byte[] data) {
        return tokens.isEmpty() ? 0 : tokens.getOrDefault(ByteBuffer.wrap(TerrainStore.digest(data)), 0);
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
        if (!tokens.isEmpty() || length == 0 || length % TerrainStore.DIGEST_BYTES != 0
                || length > TerrainStore.LIMIT * TerrainStore.DIGEST_BYTES) {
            ctx.close();
            throw new CorruptedFrameException("Invalid or repeated terrain manifest");
        }
        for (int id = -1; in.isReadable(); id--) {
            byte[] hash = new byte[TerrainStore.DIGEST_BYTES];
            in.readBytes(hash);
            tokens.put(ByteBuffer.wrap(hash), id);
        }
    }
}
