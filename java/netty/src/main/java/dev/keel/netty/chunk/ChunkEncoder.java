package dev.keel.netty.chunk;

import dev.keel.netty.chunk.codec.DeltaCodec;
import dev.keel.netty.chunk.codec.PaletteCodec;
import io.netty.buffer.ByteBuf;

import java.util.zip.CRC32;

/** Encode one record in packet order, preferring advertised terrain over session literals. */
final class ChunkEncoder {
    private final ChunkDictionary dictionary;
    private final PaletteCodec palette = new PaletteCodec();
    private final CRC32 checksum = new CRC32();
    private final TerrainManifest manifest;
    private final TerrainHistory history;
    private final DeltaCodec delta = new DeltaCodec();
    private final boolean heightmaps;
    private final boolean extended;

    ChunkEncoder(TerrainManifest manifest) {
        this(manifest, null);
    }

    ChunkEncoder(TerrainManifest manifest, TerrainHistory history) {
        this(manifest, history, false);
    }

    ChunkEncoder(TerrainManifest manifest, TerrainHistory history, boolean heightmaps) {
        this(manifest, history, heightmaps, false);
    }

    ChunkEncoder(TerrainManifest manifest, TerrainHistory history, boolean heightmaps, boolean extended) {
        dictionary = new ChunkDictionary(extended);
        this.extended = extended;
        this.manifest = manifest;
        this.history = history;
        this.heightmaps = heightmaps;
    }

    void encode(ByteBuf packet, ChunkLayout layout, ChunkStats stats) {
        int size = packet.readableBytes();
        if (!ChunkCache.eligible(size)) {
            return;
        }
        int original = layout.layers ? AnvilLayers.originalSize(packet) : size;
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
        int patches = 0;
        int offset = 0;
        int encoded = ChunkCache.HEADER + count * ChunkCache.TOKEN_BYTES;
        TerrainHistory.Match match = history == null ? null : new TerrainHistory.Match();
        for (int i = 0; i < count; i++) {
            int descriptor = layout.descriptor(i);
            descriptors[i] = descriptor;
            int length = descriptor & ~ChunkLayout.PERSIST;
            boolean terrain = (descriptor & ChunkLayout.PERSIST) != 0;
            TerrainHistory.Version version = null;
            byte[] base = null;
            byte[] bytes;
            if (terrain && match != null) {
                history.lookup(layout, i, packet, start + offset, length, match);
                version = match.current;
                base = match.base;
                bytes = version.data;
            } else {
                bytes = new byte[length];
                packet.getBytes(start + offset, bytes);
            }
            checksum.update(bytes);
            offset += bytes.length;
            int disk = terrain ? manifest.lookup(bytes, version) : 0;
            if (disk != 0) {
                persistentHits++;
            }
            tokens[i] = disk != 0 ? disk : dictionary.intern(bytes);
            if (tokens[i] == 0) {
                int grid = layout.paletteOffset(i);
                byte[] literal = bytes;
                if (grid != 0) {
                    literal = version == null ? palette.encode(bytes, grid) : version.encode(palette, grid);
                }
                int reference = base == null ? 0 : reference(base);
                byte[] patch = reference == 0 ? null : delta.encode(base, bytes);
                if (patch != null && patch.length < literal.length) {
                    descriptors[i] |= ChunkLayout.DELTA;
                    tokens[i] = reference;
                    literal = patch;
                    patches++;
                } else if (literal != bytes) {
                    descriptors[i] |= ChunkLayout.PALETTE;
                }
                literals[i] = literal;
                encoded += literal.length;
            } else {
                hits++;
            }
        }
        if (match != null && match.shared != 0) stats.shared(match.shared);
        int flags = layout.layers ? ChunkCache.LAYERS : 0;
        ChunkHeader header = layout.header();
        if (heightmaps && header != null && header.flags != 0 && literals[0] != null) {
            // The FIFO owns the original header. Only predict the outgoing copy.
            flags = header.flags;
            literals[0] = literals[0].clone();
            header.transform(literals[0], false);
        }
        packet.writerIndex(start).ensureWritable(encoded);
        packet.writeInt(-1).writeByte(0x0f).writeInt(size).writeInt((int) checksum.getValue());
        // Exact session hits need no lengths or literals. Preserve the persistence
        // bit so the client still refreshes its next-login selection.
        if (extended && hits == count && persistentHits == 0) {
            packet.writeShort(count | ChunkCache.REVISIT | flags);
            int previous = 0;
            for (int i = 0; i < count; i++) {
                boolean terrain = (descriptors[i] & ChunkLayout.PERSIST) != 0;
                if (i > 0 && tokens[i] == previous + 1) {
                    packet.writeByte(terrain ? 1 : 0);
                } else {
                    packet.writeByte(terrain ? 3 : 2).writeInt(tokens[i]);
                }
                previous = tokens[i];
            }
            stats.record(count, count, 0, 0, original - packet.readableBytes(), dictionary.retainedBytes());
            return;
        }
        packet.writeShort(count | flags);
        for (int i = 0; i < count; i++) {
            packet.writeShort(descriptors[i]).writeInt(tokens[i]);
        }
        for (byte[] literal : literals) {
            if (literal != null) {
                packet.writeBytes(literal);
            }
        }
        stats.record(count, hits, persistentHits, patches, original - encoded, dictionary.retainedBytes());
    }

    private int reference(byte[] base) {
        int id = dictionary.lookup(base);
        return id != 0 ? id : manifest.lookup(base);
    }
}
