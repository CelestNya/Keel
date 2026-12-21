package dev.keel.netty.chunk.storage;

import java.nio.ByteBuffer;

/** Coarse local position hint. Each cell spans 16 by 16 chunks. */
public final class TerrainCell {
    static final int BYTES = 2 * Integer.BYTES;
    private final int x;
    private final int z;

    private TerrainCell(int x, int z) {
        this.x = x;
        this.z = z;
    }

    public static TerrainCell at(int chunkX, int chunkZ) {
        return new TerrainCell(chunkX >> 4, chunkZ >> 4);
    }

    public long distance(TerrainCell other) {
        return Math.max(Math.abs((long) x - other.x), Math.abs((long) z - other.z));
    }

    byte[] encode() {
        return ByteBuffer.allocate(BYTES).putInt(x).putInt(z).array();
    }

    static TerrainCell decode(byte[] bytes) {
        ByteBuffer cell = ByteBuffer.wrap(bytes);
        return new TerrainCell(cell.getInt(), cell.getInt());
    }
}
