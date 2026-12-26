package dev.keel.netty.chunk;

import dev.keel.netty.chunk.codec.PaletteCodec;
import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;

import java.util.Arrays;

/** Ordered ranges of an encoded chunk. Only terrain and light ranges may cross logins. */
final class ChunkLayout {
    static final int MAX_PARTS = 512;
    static final int DELTA = 0x2000;
    static final int PALETTE = 0x4000;
    static final int PERSIST = 0x8000;
    // High 16 bits are local parsing hints. Only the low 16 go on the wire.
    private int[] descriptors = new int[32];
    private int count;
    private ChunkHeader header;

    long position() {
        return header == null ? 0 : header.position;
    }

    ChunkHeader header() {
        return header;
    }

    int count() {
        return count;
    }

    int descriptor(int index) {
        return descriptors[index] & 0xffff;
    }

    int paletteOffset(int index) {
        return descriptors[index] >>> 16;
    }

    void append(int length, boolean terrain) {
        while (length > 0) {
            if (count == MAX_PARTS) {
                throw new IllegalArgumentException("Too many chunk parts");
            }
            if (count == descriptors.length) {
                descriptors = Arrays.copyOf(descriptors, count * 2);
            }
            int size = Math.min(ChunkDictionary.BLOCK_SIZE, length);
            descriptors[count++] = size | (terrain && size >= TerrainStore.MIN_BYTES ? PERSIST : 0);
            length -= size;
        }
    }

    /** Parse a read-only view. Unrecognized modded layouts keep the original packet. */
    static ChunkLayout parse(ByteBuf packet, int sky, int block, ChunkCache.Format format) {
        try {
            return read(packet.slice(), sky, block, format);
        } catch (IndexOutOfBoundsException | IllegalArgumentException unsupported) {
            return null;
        }
    }

    static TerrainCell cell(ByteBuf packet) {
        ByteBuf header = packet.slice();
        varInt(header);
        return TerrainCell.at(header.readInt(), header.readInt());
    }

    private static ChunkLayout read(ByteBuf in, int sky, int block, ChunkCache.Format format) {
        boolean blockBiomes = format == ChunkCache.Format.BLOCK_BIOMES;
        boolean compact = blockBiomes || format == ChunkCache.Format.COMPACT;
        ChunkLayout layout = new ChunkLayout();
        layout.header = new ChunkHeader(in, compact);
        layout.append(in.readerIndex(), false);
        ByteBuf sections = in.readSlice(layout.header.sectionBytes);
        int tiny = 0;
        while (sections.readableBytes() >= 8) {
            if (compact) {
                // Group the block count with preceding small ranges. The new fluid
                // count then keeps the palette width at byte 2 of the codec input.
                sections.skipBytes(2);
                tiny += 2;
            }
            int start = sections.readerIndex();
            sections.skipBytes(2);
            int packedStart = palette(sections, 8, compact ? 4096 : 0);
            if (blockBiomes) palette(sections, 8, 4096);
            else palette(sections, 3, compact ? 64 : 0);
            int length = sections.readerIndex() - start;
            if (length < 64) {
                tiny += length;
            } else {
                layout.append(tiny, true);
                tiny = 0;
                layout.append(length, true);
                if (packedStart > 0 && length <= ChunkDictionary.BLOCK_SIZE) {
                    layout.descriptors[layout.count - 1] |= (packedStart - start) << 16;
                }
            }
        }
        if (sections.isReadable()) {
            // 1.20.1 reserves a VarInt for the entry count but writes the smaller
            // word count for single-value palettes. Keep all trailing zero bytes.
            require(format == ChunkCache.Format.NAMED_NBT && sections.readerIndex() != 0);
            tiny += sections.readableBytes();
            while (sections.isReadable()) require(sections.readByte() == 0);
        }
        layout.append(tiny, true);

        // Locate the two lists from the end, leaving entity NBT and masks opaque.
        require(sky >= 0 && sky <= 256 && block >= 0 && block <= 256);
        int lists = (sky + block) * 2050 + (sky < 128 ? 1 : 2) + (block < 128 ? 1 : 2);
        int metadata = in.readableBytes() - lists;
        require(metadata >= 0);
        in.skipBytes(metadata);
        layout.append(metadata, false);
        light(layout, in, sky);
        light(layout, in, block);
        require(!in.isReadable());
        return layout;
    }

    private static void light(ChunkLayout layout, ByteBuf in, int count) {
        int start = in.readerIndex();
        require(varInt(in) == count);
        layout.append(in.readerIndex() - start, false);
        for (int i = 0; i < count; i++) {
            require(varInt(in) == 2048);
            in.skipBytes(2048);
            layout.append(2050, true);
            // A two-byte length prefix distinguishes a nibble layer from a palette.
            layout.descriptors[layout.count - 1] |= 2 << 16;
        }
    }

    /** Consume a palette and return its packed data offset when it fits the spatial codec. */
    private static int palette(ByteBuf in, int indirectBits, int fixedCells) {
        int bits = in.readUnsignedByte();
        require(bits <= 32);
        if (bits == 0) {
            varInt(in);
        } else if (bits <= indirectBits) {
            int count = varInt(in);
            require(count <= (1 << bits));
            for (int i = 0; i < count; i++) {
                varInt(in);
            }
        }
        int words = fixedCells == 0 ? varInt(in) : bits == 0 ? 0 : 1 + (fixedCells - 1) / (64 / bits);
        int start = in.readerIndex();
        longs(in, words);
        return words > 0 && words * 8 == PaletteCodec.packedSize(bits) ? start : 0;
    }

    static void longs(ByteBuf in, int count) {
        require(count >= 0 && count <= in.readableBytes() / Long.BYTES);
        in.skipBytes(count * Long.BYTES);
    }

    static int varInt(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int b = in.readUnsignedByte();
            require(shift != 28 || b < 8);
            value |= (b & 127) << shift;
            if (b < 128) {
                return value;
            }
        }
        throw new IllegalArgumentException("Invalid VarInt");
    }

    static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Unsupported chunk layout");
        }
    }
}
