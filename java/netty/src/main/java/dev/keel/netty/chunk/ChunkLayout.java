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
    private long legacyPosition;
    boolean layers;

    static ChunkLayout layers(long position, int header) {
        ChunkLayout layout = new ChunkLayout();
        layout.layers = true;
        layout.legacyPosition = position;
        layout.append(header, false);
        return layout;
    }

    long position() {
        return header == null ? legacyPosition : header.position;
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

    static TerrainCell cell(ByteBuf packet) { return cell(packet, null); }

    static TerrainCell cell(ByteBuf packet, ChunkCache.Format legacy) {
        ByteBuf header = packet.slice();
        int id = varInt(header);
        if ((legacy == ChunkCache.Format.HEIGHTMAPS && id == 0x23)
                || (legacy == ChunkCache.Format.BITSET_SECTIONS && id == 0x25)) {
            return TerrainCell.at(signedVarInt(header), signedVarInt(header));
        }
        if (legacy == ChunkCache.Format.ANVIL && id == 0x26 && header.readableBytes() >= 19) {
            // Protocol 5 bulk terrain has its coordinates after the compressed bytes.
            int chunks = header.readUnsignedShort();
            int length = header.readInt();
            if (chunks > 0 && length >= 0 && length == header.readableBytes() - 1 - chunks * 12) {
                header.skipBytes(1 + length);
            } else header.readerIndex(1);
        }
        return TerrainCell.at(header.readInt(), header.readInt());
    }

    private static ChunkLayout read(ByteBuf in, int sky, int block, ChunkCache.Format format) {
        if (format == ChunkCache.Format.ANVIL || format == ChunkCache.Format.BULK
                || format == ChunkCache.Format.PALETTED || format == ChunkCache.Format.HEIGHTMAPS
                || format == ChunkCache.Format.BITSET_SECTIONS || format == ChunkCache.Format.LIGHT_MASKS) return legacy(in, format);
        if (format == ChunkCache.Format.BITSET_LIGHT) {
            ChunkLayout layout = new ChunkLayout();
            varInt(in);
            layout.legacyPosition = (long) signedVarInt(in) << 32 | (signedVarInt(in) & 0xffffffffL);
            in.skipBytes(1);
            for (int i = 0; i < 4; i++) longs(in, varInt(in));
            layout.append(in.readerIndex(), false);
            require(sky >= 0 && sky <= 256 && block >= 0 && block <= 256);
            light(layout, in, sky);
            light(layout, in, block);
            require(!in.isReadable());
            return layout;
        }
        boolean blockBiomes = format == ChunkCache.Format.BLOCK_BIOMES;
        boolean fluidCount = blockBiomes || format == ChunkCache.Format.COMPACT;
        boolean compact = fluidCount || format == ChunkCache.Format.FIXED_PALETTES;
        ChunkLayout layout = new ChunkLayout();
        layout.header = new ChunkHeader(in, compact);
        layout.append(in.readerIndex(), false);
        ByteBuf sections = in.readSlice(layout.header.sectionBytes);
        int tiny = 0;
        // 1.21.5 removed both word counts. 26.1 added a second short for fluids.
        int minimum = compact && !fluidCount ? 6 : 8;
        while (sections.readableBytes() >= minimum) {
            if (fluidCount) {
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
            // Minecraft can reserve more section bytes than it writes. Preserve
            // the trailing zero padding, including the fixed-palette format.
            require((format == ChunkCache.Format.NAMED_NBT || format == ChunkCache.Format.FIXED_PALETTES)
                    && sections.readerIndex() != 0);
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

    /** Only the declared terrain region enters disk snapshots. Tile entity NBT stays session-local. */
    private static ChunkLayout legacy(ByteBuf in, ChunkCache.Format format) {
        ChunkLayout layout = new ChunkLayout();
        varInt(in);
        if (format == ChunkCache.Format.BULK) {
            int chunks = in.readUnsignedShort();
            int length = in.readInt();
            in.skipBytes(1);
            require(chunks > 0 && length > 0 && length == in.readableBytes() - chunks * 12);
            layout.legacyPosition = in.getLong(in.readerIndex() + length);
            layout.append(in.readerIndex(), false);
            layout.append(length, true);
            layout.append(chunks * 12, false);
            return layout;
        }
        if (format == ChunkCache.Format.LIGHT_MASKS) {
            int x = signedVarInt(in);
            int z = signedVarInt(in);
            layout.legacyPosition = (long) x << 32 | (z & 0xffffffffL);
            in.skipBytes(1);
            int layers = Integer.bitCount(varInt(in)) + Integer.bitCount(varInt(in));
            varInt(in);
            varInt(in);
            require(layers > 0 && layers <= 36 && in.readableBytes() == layers * 2050);
            layout.append(in.readerIndex(), false);
            for (int i = 0; i < layers; i++) {
                require(varInt(in) == 2048);
                in.skipBytes(2048);
                layout.append(2050, true);
                layout.descriptors[layout.count - 1] |= 2 << 16;
            }
            return layout;
        }
        layout.legacyPosition = in.readLong();
        boolean bitSet = format == ChunkCache.Format.BITSET_SECTIONS;
        boolean full = bitSet || in.readBoolean();
        if (format == ChunkCache.Format.ANVIL) {
            in.skipBytes(4);
            int length = in.readInt();
            require(length > 0 && length == in.readableBytes());
            layout.append(in.readerIndex(), false);
            layout.append(length, true);
            return layout;
        }
        int mask = varInt(in);
        require(mask <= 0xffff);
        int sectionCount = Integer.bitCount(mask);
        if (bitSet) {
            require(mask <= 4);
            sectionCount = 0;
            for (int i = 0; i < mask; i++) sectionCount += Long.bitCount(in.readLong());
        }
        boolean maps = bitSet || format == ChunkCache.Format.HEIGHTMAPS;
        int length;
        if (maps) {
            in.readerIndex(0);
            layout.header = new ChunkHeader(in, false, format);
            length = layout.header.sectionBytes;
        } else length = varInt(in);
        require(length > 0 && length <= in.readableBytes());
        layout.append(in.readerIndex(), false);
        ByteBuf sections = in.readSlice(length);
        if (maps) {
            for (int i = 0; i < sectionCount; i++) {
                int start = sections.readerIndex();
                sections.skipBytes(2);
                int packed = palette(sections, 8, 0);
                int bytes = sections.readerIndex() - start;
                layout.append(bytes, true);
                if (packed != 0 && bytes <= ChunkDictionary.BLOCK_SIZE) {
                    layout.descriptors[layout.count - 1] |= (packed - start) << 16;
                }
            }
            require(!sections.isReadable());
        } else {
            // 1.12 interleaves section data with block and optional sky light.
            // Try both dimension layouts without assuming a particular modded dimension ID.
            if (!layout.sections112(sections, mask, full, 4096)) {
                layout.count = 1;
                require(layout.sections112(sections, mask, full, 2048));
            }
        }
        layout.append(in.readableBytes(), false);
        return layout;
    }

    private boolean sections112(ByteBuf sections, int mask, boolean full, int lightBytes) {
        ByteBuf data = sections.slice();
        try {
            for (int i = 0; i < Integer.bitCount(mask); i++) {
                int start = data.readerIndex();
                int bits = data.readUnsignedByte();
                require(bits >= 4 && bits <= 16);
                int entries = varInt(data);
                require(entries <= 256);
                for (int j = 0; j < entries; j++) varInt(data);
                int words = varInt(data);
                require(words == bits * 64);
                int packed = data.readerIndex() - start;
                longs(data, words);
                append(data.readerIndex() - start, true);
                // Only width 4 has the same padded word layout as newer block palettes.
                if (bits == 4 && data.readerIndex() - start <= ChunkDictionary.BLOCK_SIZE) {
                    descriptors[count - 1] |= (packed | PaletteCodec.LEGACY_GRID) << 16;
                }
                data.skipBytes(lightBytes);
                for (int j = 0; j < lightBytes; j += 2048) {
                    append(2048, true);
                    descriptors[count - 1] |= PaletteCodec.LEGACY_GRID << 16;
                }
            }
            if (full) {
                data.skipBytes(256);
                append(256, true);
            }
            return !data.isReadable();
        } catch (IndexOutOfBoundsException | IllegalArgumentException unsupported) {
            return false;
        }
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
        int value = signedVarInt(in);
        require(value >= 0);
        return value;
    }

    private static int signedVarInt(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int b = in.readUnsignedByte();
            require(shift != 28 || b < 16);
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
