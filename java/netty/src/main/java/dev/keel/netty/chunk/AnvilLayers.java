package dev.keel.netty.chunk;

import dev.keel.core.nativeio.NativeGrid;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Adler32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Protocol 5 single and bulk terrain. The dictionary stores compact columns, never inflated chunks. */
final class AnvilLayers {
    private static final int HEADER = 8;
    private static final int SINGLE_HEADER = 18;
    private static final int PARTIAL = 2;
    private static final int COLUMN = 12;
    private static final int MAX_RAW = 5 * (16 * 20480 + 256);
    // The packed header also carries the sender's original size and the zlib trailer.
    private static final int PACKED = HEADER + 8;
    private static final int STORED_BLOCK = 65535;
    // One spare inflation buffer per JVM. Concurrent senders never wait or share live data.
    private static final AtomicReference<byte[]> SPARE = new AtomicReference<>();
    private final NativeGrid grid = new NativeGrid();
    private final byte[] indices = new byte[256];

    private static int expected(ByteBuf packet, int offset, int count, boolean sky, boolean wide, boolean full) {
        int size = full ? count * 256 : 0;
        for (int i = 0; i < count; i++, offset += COLUMN) {
            int mask = packet.getUnsignedShort(offset + 8);
            int add = packet.getUnsignedShort(offset + 10);
            if ((add & ~mask) != 0 || (wide && add != 0)) return -1;
            size += Integer.bitCount(mask) * ((wide ? 18432 : 8192) + (sky ? 2048 : 0))
                    + Integer.bitCount(add) * 2048;
        }
        return size;
    }

    /** Try the two known layouts. A modded payload or an expensive literal keeps the old path. */
    ChunkLayout pack(ByteBuf original) {
        ByteBuf in = original.slice();
        if (in.readableBytes() < HEADER) return null;
        int count = in.getUnsignedShort(1);
        int length = in.getInt(3);
        if (in.getUnsignedByte(0) != 38 || count < 1 || count > 5 || in.getUnsignedByte(7) > 1
                || length <= 0 || length != in.readableBytes() - HEADER - COLUMN * count) return null;
        boolean sky = in.getBoolean(7);
        int tail = HEADER + length;
        return inflate(original, in.slice(tail, COLUMN * count), count, sky, true, HEADER, length);
    }

    /** S21 stores its masks before zlib, with no sky bit. Infer light layout only on an exact size match. */
    ChunkLayout packSingle(ByteBuf original) {
        ByteBuf in = original.slice();
        if (in.readableBytes() < SINGLE_HEADER || in.getUnsignedByte(0) != 33
                || in.getUnsignedByte(9) > 1 || in.getShort(10) == 0) return null;
        int length = in.getInt(14);
        if (length != in.readableBytes() - SINGLE_HEADER) return null;
        ByteBuf column = Unpooled.buffer(COLUMN, COLUMN);
        try {
            column.writeLong(in.getLong(1)).writeInt(in.getInt(10));
            return inflate(original, column, 1, true, in.getBoolean(9), SINGLE_HEADER, length);
        } finally {
            column.release();
        }
    }

    private ChunkLayout inflate(ByteBuf original, ByteBuf columns, int count, boolean sky, boolean full,
                                int header, int length) {
        ByteBuf in = original.slice();
        int limit = Math.max(expected(columns, 0, count, sky, false, full),
                expected(columns, 0, count, sky, true, full));
        if (limit <= 0 || limit > MAX_RAW || length < 6 || length > limit / 3) return null;
        byte[] raw = SPARE.getAndSet(null);
        if (raw == null || raw.length < limit) raw = new byte[limit];
        Inflater inflater = new Inflater();
        try {
            if (in.hasArray()) inflater.setInput(in.array(), in.arrayOffset() + header, length);
            else {
                byte[] compressed = new byte[length];
                in.getBytes(header, compressed);
                inflater.setInput(compressed);
            }
            int size = inflater.inflate(raw, 0, limit);
            if (!inflater.finished() || inflater.getRemaining() != 0 || length > size / 3) return null;
            boolean single = header == SINGLE_HEADER;
            if (single && size != expected(columns, 0, count, true, false, full)
                    && size != expected(columns, 0, count, true, true, full)) sky = false;
            boolean wide = size != expected(columns, 0, count, sky, false, full);
            if (wide && size != expected(columns, 0, count, sky, true, full)) return null;
            return packColumns(original, columns, count, sky, full, raw, size, wide, in.getInt(header + length - 4));
        } catch (DataFormatException invalid) {
            return null;
        } finally {
            inflater.end();
            SPARE.compareAndSet(null, raw);
        }
    }

    private ChunkLayout packColumns(ByteBuf original, ByteBuf columns, int count, boolean sky, boolean full,
                                    byte[] raw, int size, boolean wide, int trailer) {
        ByteBuf packed = Unpooled.buffer(original.readableBytes() + 4096);
        try {
            packed.writeByte(original.getByte(original.readerIndex())).writeShort(count).writeInt(size)
                    .writeByte((sky ? 1 : 0) | (full ? 0 : PARTIAL))
                    .writeInt(original.readableBytes()).writeInt(trailer).writeBytes(columns, 0, COLUMN * count);
            ChunkLayout layout = ChunkLayout.layers(columns.getLong(0), packed.writerIndex());
            int pos = 0;
            for (int c = 0; c < count; c++) {
                int start = packed.writerIndex();
                int sections = Integer.bitCount(columns.getUnsignedShort(c * COLUMN + 8));
                int add = Integer.bitCount(columns.getUnsignedShort(c * COLUMN + 10));
                int planes = wide ? 4 : 1;
                for (int j = 0; j < sections * planes; j++) {
                    int stride = wide ? 2 : 1;
                    blocks(packed, raw, pos + j % stride, stride);
                    if (packed.writerIndex() >= original.readableBytes()) return null;
                    if ((j + 1) % stride == 0) pos += stride * 4096;
                }
                for (int j = 0; j < sections * ((wide ? 1 : 2) + (sky ? 1 : 0)) + add; j++) {
                    light(packed, raw, pos);
                    if (packed.writerIndex() >= original.readableBytes()) return null;
                    pos += 2048;
                }
                if (full) {
                    packed.writeBytes(raw, pos, 256);
                    pos += 256;
                }
                if (packed.writerIndex() >= original.readableBytes()) return null;
                layout.append(packed.writerIndex() - start, true);
            }
            if (pos != size || !ChunkCache.eligible(packed.readableBytes())
                    || packed.readableBytes() + ChunkCache.HEADER + layout.count() * ChunkCache.TOKEN_BYTES
                    >= original.readableBytes()) return null;
            original.writerIndex(original.readerIndex()).writeBytes(packed);
            return layout;
        } finally {
            packed.release();
        }
    }

    private void blocks(ByteBuf out, byte[] raw, int pos, int stride) {
        int end = pos + stride * 4096;
        int next = pos + stride;
        while (next < end && raw[next] == raw[pos]) next += stride;
        if (next == end) {
            out.writeByte(1).writeByte(raw[pos]);
            return;
        }
        Arrays.fill(indices, (byte) 0);
        int start = out.writerIndex();
        out.writeByte(0);
        int count = 0;
        ByteBuffer data = grid.input(2048);
        for (int i = 0; i < 4096; i += 16) {
            long word = 0;
            for (int j = 0; j < 16; j++) {
                int value = raw[pos + (i + j) * stride] & 255;
                if (indices[value] == 0) {
                    if (count == 16) {
                        literal(out, start, raw, pos, stride);
                        return;
                    }
                    indices[value] = (byte) ++count;
                    out.writeByte(value);
                }
                word |= (long) (indices[value] - 1) << (4 * j);
            }
            data.putLong(word);
        }
        out.setByte(start, count);

        ByteBuffer encoded = grid.transform(4, false, false);
        if (encoded.hasRemaining()) out.writeShort(encoded.remaining()).writeBytes(encoded);
        else literal(out, start, raw, pos, stride);
    }

    private static void literal(ByteBuf out, int start, byte[] raw, int pos, int stride) {
        out.writerIndex(start).writeByte(0);
        if (stride == 1) out.writeBytes(raw, pos, 4096);
        else for (int i = 0; i < 4096; i++) out.writeByte(raw[pos + i * stride]);
    }

    private void light(ByteBuf out, byte[] raw, int pos) {
        int i = 1;
        while (i < 2048 && raw[pos + i] == raw[pos]) i++;
        if (i == 2048) {
            out.writeByte(1).writeByte(raw[pos]);
            return;
        }
        grid.input(2048).put(raw, pos, 2048);
        ByteBuffer encoded = grid.transform(4, true, false);
        if (encoded.hasRemaining()) out.writeByte(2).writeShort(encoded.remaining()).writeBytes(encoded);
        else out.writeByte(0).writeBytes(raw, pos, 2048);
    }

    static int originalSize(ByteBuf packet) {
        return packet.getInt(packet.readerIndex() + HEADER);
    }

    static int rawSize(ByteBuf packet) {
        if (packet.readableBytes() < PACKED || !ChunkCache.eligible(originalSize(packet))
                || originalSize(packet) <= packet.readableBytes()) throw invalid();
        int n = packet.getUnsignedShort(1);
        int size = packet.getInt(3);
        boolean single = packet.getUnsignedByte(0) == 33;
        if ((single ? n != 1 : packet.getUnsignedByte(0) != 38) || n < 1 || n > 5
                || packet.getUnsignedByte(7) > (single ? 3 : 1)
                || size < 256 || size > MAX_RAW || packet.readableBytes() < PACKED + COLUMN * n) throw invalid();
        return size;
    }

    ByteBuf unpack(ByteBuf packet, int size) {
        ByteBuf in = packet.slice();
        int n = in.getUnsignedShort(1);
        boolean single = in.getUnsignedByte(0) == 33;
        int header = single ? SINGLE_HEADER : HEADER;
        boolean sky = (in.getByte(7) & 1) != 0;
        boolean full = (in.getByte(7) & PARTIAL) == 0;
        boolean wide = size != expected(in, PACKED, n, sky, false, full);
        if (wide && size != expected(in, PACKED, n, sky, true, full)) throw invalid();
        int blocks = (size + STORED_BLOCK - 1) / STORED_BLOCK;
        int length = 2 + blocks * 5 + size + 4;
        byte[] raw = new byte[header + length + (single ? 0 : n * COLUMN)];
        int pos = 0;
        in.skipBytes(PACKED + n * COLUMN);
        for (int c = 0; c < n; c++) {
            int sections = Integer.bitCount(in.getUnsignedShort(PACKED + c * COLUMN + 8));
            int add = Integer.bitCount(in.getUnsignedShort(PACKED + c * COLUMN + 10));
            int stride = wide ? 2 : 1;
            for (int j = 0; j < sections * (wide ? 4 : 1); j++) {
                restoreBlocks(in, raw, pos + j % stride, stride);
                if ((j + 1) % stride == 0) pos += stride * 4096;
            }
            for (int j = 0; j < sections * ((wide ? 1 : 2) + (sky ? 1 : 0)) + add; j++) {
                int tag = in.readUnsignedByte();
                if (tag == 0) in.readBytes(raw, pos, 2048);
                else if (tag == 1) Arrays.fill(raw, pos, pos + 2048, in.readByte());
                else if (tag == 2) decodeGrid(in, true).get(raw, pos, 2048);
                else throw invalid();
                pos += 2048;
            }
            if (full) {
                in.readBytes(raw, pos, 256);
                pos += 256;
            }
        }
        if (in.isReadable() || pos != size) throw invalid();
        Adler32 adler = new Adler32();
        adler.update(raw, 0, size);
        int trailer = packet.getInt(HEADER + 4);
        if ((int) adler.getValue() != trailer) throw invalid();

        // Minecraft immediately inflates this local buffer. Build RFC 1951 stored blocks
        // backwards in the same array, without a second terrain copy or another compressor.
        ByteBuffer out = ByteBuffer.wrap(raw);
        for (int i = blocks - 1; i >= 0; --i) {
            int start = i * STORED_BLOCK;
            int bytes = Math.min(size - start, STORED_BLOCK);
            int dest = header + 2 + start + 5 * i;
            System.arraycopy(raw, start, raw, dest + 5, bytes);
            raw[dest] = (byte) (i == blocks - 1 ? 1 : 0);
            out.putShort(dest + 1, Short.reverseBytes((short) bytes));
            out.putShort(dest + 3, Short.reverseBytes((short) ~bytes));
        }
        out.putInt(header + length - 4, trailer);
        if (single) {
            return Unpooled.wrappedBuffer(raw).clear().writeByte(33).writeLong(in.getLong(PACKED))
                    .writeBoolean(full).writeInt(in.getInt(PACKED + 8)).writeInt(length)
                    .writeShort(0x7801).writerIndex(header + length);
        }
        return Unpooled.wrappedBuffer(raw).clear().writeByte(38).writeShort(n).writeInt(length)
                .writeBoolean(sky).writeShort(0x7801).writerIndex(HEADER + length).writeBytes(packet, PACKED, n * COLUMN);
    }

    private void restoreBlocks(ByteBuf in, byte[] raw, int pos, int stride) {
        int count = in.readUnsignedByte();
        if (count > 16) throw invalid();
        in.readBytes(indices, 0, count);
        if (count <= 1 && stride == 1) {
            if (count == 0) in.readBytes(raw, pos, 4096);
            else Arrays.fill(raw, pos, pos + 4096, indices[0]);
            return;
        }
        if (count <= 1) {
            for (int i = 0; i < 4096; i++) raw[pos + i * stride] = count == 0 ? in.readByte() : indices[0];
            return;
        }
        ByteBuffer data = decodeGrid(in, false);
        while (data.hasRemaining()) {
            long word = data.getLong();
            for (int j = 0; j < 16; j++, word >>>= 4) {
                int index = (int) word & 15;
                if (index >= count) throw invalid();
                raw[pos] = indices[index];
                pos += stride;
            }
        }
    }

    private ByteBuffer decodeGrid(ByteBuf in, boolean light) {
        int length = in.readUnsignedShort();
        if (length < 4 || length >= 2048 || length > in.readableBytes()) throw invalid();
        in.readBytes(grid.input(length));
        ByteBuffer decoded = grid.transform(4, light, true);
        if (decoded.remaining() != 2048) throw invalid();
        return decoded;
    }

    private static CorruptedFrameException invalid() {
        return new CorruptedFrameException("Invalid Anvil layers");
    }
}
