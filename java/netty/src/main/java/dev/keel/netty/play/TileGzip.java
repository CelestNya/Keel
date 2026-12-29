package dev.keel.netty.play;

import dev.keel.netty.ConnectionMetrics;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Protocol 5 S35: expose a single vanilla gzip compound to the outer Zstd stream. */
final class TileGzip {
    private static final int HEADER = 14; // packet ID, x/y/z, action, signed short gzip length
    private static final int LIMIT = 16384;
    private static final int OVERHEAD = 10 + 5 + 8; // header, stored block, trailer
    private final byte[] plain = new byte[LIMIT];
    private final CRC32 crc = new CRC32();

    boolean encode(ByteBuf packet) {
        int start = packet.readerIndex();
        int length = packet.readableBytes() - HEADER;
        if (length < 64 || length > LIMIT || packet.getByte(start) != 53
                || packet.getShort(start + 12) != length || packet.getInt(start + HEADER) != 0x1f8b0800) return false;
        int end = packet.writerIndex();
        int size = Integer.reverseBytes(packet.getInt(end - 4));
        if (size < 4 || size > LIMIT || size > length * 8 || size > length + packet.maxWritableBytes()) return false;
        Inflater inflater = new Inflater(true);
        try {
            // Include one trailer byte for the raw inflater's lookahead and require exact consumption.
            byte[] input = new byte[length - 17];
            packet.getBytes(start + HEADER + 10, input);
            inflater.setInput(input);
            if (inflater.inflate(plain, 0, size) != size || !inflater.finished() || inflater.getRemaining() != 1
                    || plain[0] != 10) return false;
            crc.reset();
            crc.update(plain, 0, size);
            if (Integer.reverseBytes(packet.getInt(end - 8)) != (int) crc.getValue()) return false;
        } catch (DataFormatException unsupported) {
            return false;
        } finally {
            inflater.end();
        }
        packet.setByte(start, PlayCompression.TILE).writerIndex(start + HEADER).writeBytes(plain, 0, size);
        return true;
    }

    static ByteBuf decode(ChannelHandlerContext ctx, ByteBuf in, int remaining) {
        int size = in.readableBytes() - (HEADER - 1);
        int length = size + OVERHEAD;
        if (size < 4 || size > LIMIT || HEADER + length > remaining) throw invalid();
        int start = in.readerIndex();
        int original = in.getShort(start + 11);
        if (original < 64 || original > LIMIT || size > original * 8 || in.getByte(start + 13) != 10) throw invalid();
        byte[] raw = new byte[size];
        in.getBytes(start + 13, raw);
        CRC32 crc = new CRC32();
        crc.update(raw);
        ConnectionMetrics metrics = ConnectionMetrics.of(ctx.channel());
        if (metrics != null) metrics.originalTileBytes(original + HEADER);
        // Minecraft immediately opens the member. Avoid a second Deflater on the client.
        ByteBuf packet = ctx.alloc().buffer(HEADER + length, HEADER + length);
        packet.writeByte(53).writeBytes(in, 11).writeShort(length);
        in.skipBytes(2 + size);
        return packet.writeInt(0x1f8b0800).writeInt(0).writeShort(255).writeByte(1)
                .writeShort(Short.reverseBytes((short) size)).writeShort(Short.reverseBytes((short) ~size))
                .writeBytes(raw).writeInt(Integer.reverseBytes((int) crc.getValue())).writeInt(Integer.reverseBytes(size));
    }

    private static CorruptedFrameException invalid() {
        return new CorruptedFrameException("Invalid protocol 5 tile update");
    }
}
