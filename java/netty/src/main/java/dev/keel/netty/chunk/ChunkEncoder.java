package dev.keel.netty.chunk;

import dev.keel.netty.chunk.codec.PaletteCodec;
import io.netty.buffer.ByteBuf;

import java.util.zip.CRC32;

/** Encode one record in packet order, preferring advertised terrain over session literals. */
final class ChunkEncoder {
    private final ChunkDictionary dictionary = new ChunkDictionary();
    private final PaletteCodec palette = new PaletteCodec();
    private final CRC32 checksum = new CRC32();
    private final TerrainManifest manifest;

    ChunkEncoder(TerrainManifest manifest) {
        this.manifest = manifest;
    }

    void encode(ByteBuf packet, ChunkLayout layout, ChunkStats stats) {
        int size = packet.readableBytes();
        if (!ChunkCache.eligible(size)) {
            return;
        }
        int count = layout.count();
        int start = packet.readerIndex();
        // Collect immutable literals first, then overwrite the packet in place.
        // No cached array aliases Netty's pooled buffers.
        byte[][] literals = new byte[count][];
        int[] tokens = new int[count];
        int[] descriptors = new int[count];
        checksum.reset();
        int hits = 0;
        int persistentHits = 0;
        int offset = 0;
        int encoded = ChunkCache.HEADER + count * ChunkCache.TOKEN_BYTES;
        for (int i = 0; i < count; i++) {
            int descriptor = layout.descriptor(i);
            descriptors[i] = descriptor;
            byte[] bytes = new byte[descriptor & ~ChunkLayout.PERSIST];
            packet.getBytes(start + offset, bytes);
            checksum.update(bytes);
            offset += bytes.length;
            int disk = (descriptor & ChunkLayout.PERSIST) != 0 ? manifest.lookup(bytes) : 0;
            if (disk != 0) {
                persistentHits++;
            }
            tokens[i] = disk != 0 ? disk : dictionary.intern(bytes);
            if (tokens[i] == 0) {
                int grid = layout.paletteOffset(i);
                byte[] literal = grid == 0 ? bytes : palette.encode(bytes, grid);
                if (literal != bytes) {
                    descriptors[i] |= ChunkLayout.PALETTE;
                }
                literals[i] = literal;
                encoded += literal.length;
            } else {
                hits++;
            }
        }
        packet.writerIndex(start).ensureWritable(encoded);
        packet.writeInt(-1).writeByte(0x0f).writeInt(size).writeInt((int) checksum.getValue());
        packet.writeShort(count);
        for (int i = 0; i < count; i++) {
            packet.writeShort(descriptors[i]).writeInt(tokens[i]);
        }
        for (byte[] literal : literals) {
            if (literal != null) {
                packet.writeBytes(literal);
            }
        }
        stats.record(count, hits, persistentHits, size - encoded, dictionary.retainedBytes());
    }
}
