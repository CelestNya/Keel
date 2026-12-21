package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Event-loop owner of the one immutable offer and the independent next-login selection. */
final class TerrainSnapshot {
    private static final int TRIGGER_RADIUS = 1;
    private static final int OFFER_RADIUS = 2;

    private TerrainSelection selection;
    private Consumer<List<TerrainRange>> announce;
    private List<TerrainRange> candidates = Collections.emptyList();
    private List<TerrainRange> advertised = Collections.emptyList();
    private TerrainCell position;

    void activate(Consumer<List<TerrainRange>> announce) {
        this.announce = announce;
        selection = new TerrainSelection();
    }

    boolean active() {
        return selection != null;
    }

    void load(List<TerrainRange> entries) {
        if (!advertised.isEmpty()) {
            return;
        }
        candidates = entries;
        if (position != null) {
            offerNearby();
        }
    }

    /** Called only after the entire chunk record has passed validation. */
    void observe(TerrainCell cell, byte[][] ranges) {
        boolean moved = position == null || cell.distance(position) != 0;
        position = cell;
        for (byte[] bytes : ranges) {
            if (bytes != null) {
                selection.remember(cell, bytes);
            }
        }
        if (moved) {
            offerNearby();
        }
    }

    private void offerNearby() {
        if (candidates.isEmpty() || candidates.stream()
                .noneMatch(entry -> entry.cell().distance(position) <= TRIGGER_RADIUS)) {
            return;
        }
        // Include one extra ring for motion and large view distances.
        List<TerrainRange> nearby = new ArrayList<>();
        for (TerrainRange entry : candidates) {
            if (entry.cell().distance(position) <= OFFER_RADIUS) {
                nearby.add(entry);
            }
        }
        candidates = Collections.emptyList();
        if (nearby.size() > TerrainManifest.MAX_ENTRIES) {
            // Prioritize the whole trigger ring equally. The first chunk can lie
            // on a cell boundary. A stable sort preserves the cost rank in each ring.
            nearby.sort((a, b) -> Boolean.compare(b.cell().distance(position) > TRIGGER_RADIUS,
                    a.cell().distance(position) > TRIGGER_RADIUS));
            nearby.subList(0, nearby.size() - TerrainManifest.MAX_ENTRIES).clear();
        }
        advertised = Collections.unmodifiableList(nearby);
        announce.accept(advertised);
    }

    byte[] resolve(int token) {
        if (token >= 0 || token < -advertised.size()) {
            throw new CorruptedFrameException("Unadvertised terrain reference");
        }
        return advertised.get(-token - 1).data();
    }

    List<TerrainRange> entries() {
        return selection.entries();
    }
}
