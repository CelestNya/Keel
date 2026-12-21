package dev.keel.netty.chunk.storage;

import java.nio.ByteBuffer;

/** Immutable-by-ownership payload with a local hint about its last use. */
public final class TerrainRange {
    private final TerrainCell cell;
    private final byte[] data;
    private final ByteBuffer digest;

    public TerrainRange(TerrainCell cell, byte[] data) {
        this.cell = cell;
        this.data = data;
        this.digest = ByteBuffer.wrap(TerrainStore.digest(data)).asReadOnlyBuffer();
    }

    public TerrainCell cell() {
        return cell;
    }

    /** Shared literal. Callers must never mutate these bytes. */
    public byte[] data() {
        return data;
    }

    public ByteBuffer identifier() {
        return digest.duplicate();
    }
}
