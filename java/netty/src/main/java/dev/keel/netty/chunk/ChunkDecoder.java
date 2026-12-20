package dev.keel.netty.chunk;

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
    private final CRC32 checksum = new CRC32();
    private ChunkDictionary dictionary;
    private int remaining = READ_BUDGET;
    private boolean failed;

    ChunkDecoder(ChunkStats stats) {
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
        int count = ChunkCache.blocks(size);
        if (in.readableBytes() < count * Integer.BYTES) {
            throw new CorruptedFrameException("Truncated chunk table");
        }
        ByteBuf tokens = in.readSlice(count * Integer.BYTES);
        remaining -= size;
        if (dictionary == null) {
            dictionary = new ChunkDictionary();
        }
        ByteBuf packet = ctx.alloc().buffer(size, size);
        boolean complete = false;
        try {
            int hits = 0;
            checksum.reset();
            for (int i = 0; i < count; i++) {
                int length = Math.min(BLOCK_SIZE, size - i * BLOCK_SIZE);
                int id = tokens.readInt();
                byte[] bytes;
                if (id == 0) {
                    if (in.readableBytes() < length) {
                        throw new CorruptedFrameException("Truncated chunk literal");
                    }
                    bytes = new byte[length];
                    in.readBytes(bytes);
                    dictionary.insert(bytes, 0);
                } else {
                    bytes = dictionary.resolve(id);
                    if (bytes.length != length) {
                        throw new CorruptedFrameException("Wrong chunk block length");
                    }
                    hits++;
                }
                checksum.update(bytes);
                packet.writeBytes(bytes);
            }
            if (in.isReadable() || expected != (int) checksum.getValue()) {
                throw new CorruptedFrameException("Inconsistent chunk record");
            }
            stats.record(count, hits, size - encoded, dictionary.retainedBytes());
            complete = true;
            return packet;
        } finally {
            if (!complete) {
                packet.release();
            }
        }
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        remaining = READ_BUDGET;
        super.channelReadComplete(ctx);
    }
}
