package dev.keel.netty.chunk;

import io.netty.handler.codec.CorruptedFrameException;

import java.util.Collections;
import java.util.List;

/** Stable advertised IDs for this login, independent of selection for the next login. */
final class TerrainSnapshot {
    private TerrainSelection selection;
    private List<byte[]> advertised = Collections.emptyList();

    void activate() {
        selection = new TerrainSelection();
    }

    boolean active() {
        return selection != null;
    }

    void pin(List<byte[]> entries) {
        advertised = entries;
    }

    byte[] resolve(int token) {
        if (token >= 0 || token < -advertised.size()) {
            throw new CorruptedFrameException("Unadvertised terrain reference");
        }
        return advertised.get(-token - 1);
    }

    void remember(byte[] data) {
        selection.remember(data);
    }

    List<byte[]> entries() {
        return selection.entries();
    }
}
