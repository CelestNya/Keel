package dev.keel.netty.chunk;

import dev.keel.netty.chunk.codec.PaletteCodec;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.List;
import java.util.zip.CRC32;

import static dev.keel.netty.chunk.ChunkDictionary.BLOCK_SIZE;

/** Client-side inverse transform. Input consists of complete packets from the length splitter. */
final class ChunkDecoder extends MessageToMessageDecoder<ByteBuf> {
    private static final int READ_BUDGET = 16 << 20;
    private final ChunkStats stats;
    private final TerrainSnapshot snapshot;
    private final PaletteCodec palette = new PaletteCodec();
    private final CRC32 checksum = new CRC32();
    private ChunkDictionary dictionary;
    private int remaining = READ_BUDGET;
    private boolean failed;

    ChunkDecoder(ChunkStats stats, TerrainSnapshot snapshot) {
        this.snapshot = snapshot;
        this.stats = stats;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (failed) {
            return;
        }
        int start = in.readerIndex();
        // VarInt -1 cannot be a vanilla packet ID.
        if (in.readableBytes() < 5 || in.getInt(start) != -1 || in.getByte(start + 4) != 0x0f) {
            out.add(in.retain());
            return;
        }
        try {
            out.add(restore(ctx, in));
        } catch (RuntimeException error) {
            failed = true;
            ctx.close();
            throw error;
        }
    }

    private ByteBuf restore(ChannelHandlerContext ctx, ByteBuf in) {
        int encoded = in.readableBytes();
        if (encoded < ChunkCache.HEADER) {
            throw new CorruptedFrameException("Truncated chunk record");
        }
        in.skipBytes(5);
        int size = in.readInt();
        int expected = in.readInt();
        if (!ChunkCache.eligible(size) || size > remaining) {
            throw new CorruptedFrameException("Chunk output limit exceeded");
        }
        int count = in.readUnsignedShort();
        if (count == 0 || count > ChunkLayout.MAX_PARTS || in.readableBytes() < count * ChunkCache.TOKEN_BYTES) {
            throw new CorruptedFrameException("Truncated chunk table");
        }
        ByteBuf tokens = in.readSlice(count * ChunkCache.TOKEN_BYTES);
        remaining -= size;
        if (dictionary == null) {
            dictionary = new ChunkDictionary();
        }
        ByteBuf packet = ctx.alloc().buffer(size, size);
        boolean complete = false;
        try {
            byte[][] remember = snapshot != null && snapshot.active() ? new byte[count][] : null;
            int hits = 0;
            int persistentHits = 0;
            checksum.reset();
            for (int i = 0; i < count; i++) {
                int descriptor = tokens.readUnsignedShort();
                int length = descriptor & ~(ChunkLayout.PERSIST | ChunkLayout.PALETTE);
                boolean terrain = (descriptor & ChunkLayout.PERSIST) != 0;
                if (length < 1 || length > BLOCK_SIZE || length > packet.writableBytes()
                        || (terrain && length < TerrainStore.MIN_BYTES)) {
                    throw new CorruptedFrameException("Invalid chunk range");
                }
                int id = tokens.readInt();
                boolean spatial = (descriptor & ChunkLayout.PALETTE) != 0;
                byte[] bytes = readBlock(in, length, terrain, spatial, id);
                if (id != 0) {
                    hits++;
                    if (id < 0) {
                        persistentHits++;
                    }
                }
                if (terrain && remember != null) {
                    remember[i] = bytes;
                }
                checksum.update(bytes);
                packet.writeBytes(bytes);
            }
            if (packet.readableBytes() != size || in.isReadable() || expected != (int) checksum.getValue()) {
                throw new CorruptedFrameException("Inconsistent chunk record");
            }
            if (remember != null) {
                snapshot.observe(ChunkLayout.cell(packet), remember);
            }
            stats.record(count, hits, persistentHits, size - encoded, dictionary.retainedBytes());
            complete = true;
            return packet;
        } finally {
            if (!complete) {
                packet.release();
            }
        }
    }

    private byte[] readBlock(ByteBuf in, int length, boolean terrain, boolean spatial, int id) {
        if (spatial && (!terrain || id != 0)) {
            throw new CorruptedFrameException("Expected palette literal");
        }
        if (id == 0) {
            byte[] bytes;
            if (spatial) {
                bytes = palette.decode(in, length);
            } else {
                if (in.readableBytes() < length) {
                    throw new CorruptedFrameException("Truncated chunk literal");
                }
                bytes = new byte[length];
                in.readBytes(bytes);
            }
            dictionary.acceptLiteral(bytes);
            return bytes;
        }
        if (id < 0 && (!terrain || snapshot == null)) {
            throw new CorruptedFrameException("Unexpected persistent reference");
        }
        byte[] bytes = id < 0 ? snapshot.resolve(id) : dictionary.resolve(id);
        if (bytes.length != length) {
            throw new CorruptedFrameException("Wrong chunk block length");
        }
        return bytes;
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        remaining = READ_BUDGET;
        super.channelReadComplete(ctx);
    }
}
