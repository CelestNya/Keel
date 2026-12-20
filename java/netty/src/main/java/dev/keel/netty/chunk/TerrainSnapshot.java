package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainStore;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable advertised IDs for this login, independent of the next snapshot's LRU. */
final class TerrainSnapshot {
    private boolean active;
    private List<byte[]> advertised = Collections.emptyList();
    private final Map<ByteBuffer, byte[]> recent = new LinkedHashMap<>(64, 0.75f, true);

    void activate() {
        active = true;
    }

    boolean active() {
        return active;
    }

    void advertise(List<byte[]> entries, ByteBuf output) {
        advertised = entries;
        for (byte[] bytes : entries) {
            output.writeBytes(TerrainStore.digest(bytes));
        }
    }

    byte[] resolve(int token) {
        if (token >= 0 || token < -advertised.size()) {
            throw new CorruptedFrameException("Unadvertised terrain reference");
        }
        return advertised.get(-token - 1);
    }

    void remember(byte[] data) {
        recent.put(ByteBuffer.wrap(TerrainStore.digest(data)), data);
        if (recent.size() > TerrainStore.LIMIT) {
            recent.remove(recent.keySet().iterator().next());
        }
    }

    List<byte[]> entries() {
        return new ArrayList<>(recent.values());
    }
}
