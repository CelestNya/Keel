package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Append-only tokens stay pinned across dimension changes, including in-flight replies. */
final class TerrainSnapshot {
    private static final int TRIGGER_RADIUS = 1;
    private static final int OFFER_RADIUS = 2;

    private TerrainSelection selection;
    private Consumer<List<TerrainRange>> announce;
    private List<TerrainRange> candidates = Collections.emptyList();
    private final List<TerrainRange> advertised = new ArrayList<>();
    private final boolean regional;
    private int offers;
    private TerrainCell position;

    TerrainSnapshot() { this(false); }

    TerrainSnapshot(boolean regional) { this.regional = regional; }

    boolean canOffer() {
        return offers < (regional ? 4 : 1) && advertised.size() < TerrainManifest.MAX_ENTRIES;
    }

    void changeDimension() {
        position = null;
        candidates = Collections.emptyList();
        selection = new TerrainSelection();
    }

    void activate(Consumer<List<TerrainRange>> announce) {
        this.announce = announce;
        selection = new TerrainSelection();
    }

    boolean active() {
        return selection != null;
    }

    void load(List<TerrainRange> entries) {
        if (!canOffer()) {
            return;
        }
        candidates = entries;
        if (position != null) {
            offerNearby();
        }
    }

    /** Called only after the entire chunk record has passed validation. */
    void observe(TerrainCell cell, byte[][] ranges) {
        observe(cell, ranges, null);
    }

    void observe(TerrainCell cell, byte[][] ranges, int[] diskTokens) {
        boolean moved = position == null || cell.distance(position) != 0;
        position = cell;
        for (int i = 0; i < ranges.length; i++) {
            byte[] bytes = ranges[i];
            if (bytes != null) {
                int token = diskTokens == null ? 0 : diskTokens[i];
                selection.remember(cell, bytes, token < 0 ? advertised.get(-token - 1) : null);
            }
        }
        if (moved) {
            offerNearby();
        }
    }

    private void offerNearby() {
        if (!canOffer() || candidates.isEmpty() || candidates.stream()
                .noneMatch(entry -> entry.cell().distance(position) <= TRIGGER_RADIUS)) {
            return;
        }
        // Include one extra ring for motion and large view distances.
        List<TerrainRange> nearby = new ArrayList<>();
        boolean distantCandidates = false;
        for (TerrainRange entry : candidates) {
            if (entry.cell().distance(position) > OFFER_RADIUS) {
                distantCandidates = true;
            } else if (!selection.contains(entry)) {
                // Disk I/O may finish after several verified batches. Their
                // literals are already available through the session FIFO.
                nearby.add(entry);
            }
        }
        if (nearby.isEmpty()) {
            if (distantCandidates) {
                candidates = new ArrayList<>(candidates);
                candidates.removeIf(entry -> entry.cell().distance(position) <= OFFER_RADIUS);
            } else {
                candidates = Collections.emptyList();
            }
            return;
        }
        int limit = TerrainManifest.MAX_ENTRIES - advertised.size();
        if (regional && offers == 0 && distantCandidates) limit -= 512;
        if (nearby.size() > limit) {
            // Prioritize the whole trigger ring equally. The first chunk can lie
            // on a cell boundary. A stable sort preserves the cost rank in each ring.
            nearby.sort((a, b) -> Boolean.compare(b.cell().distance(position) > TRIGGER_RADIUS,
                    a.cell().distance(position) > TRIGGER_RADIUS));
            nearby.subList(0, nearby.size() - limit).clear();
        }
        offers++;
        advertised.addAll(nearby);
        // Only keep distant candidates. Crossing a cell boundary must not
        // immediately consume the reserve on the same group of nearby chunks.
        List<TerrainRange> distant = new ArrayList<>();
        if (canOffer()) {
            for (int i = candidates.size() - 1; i >= 0 && distant.size() < TerrainManifest.MAX_ENTRIES - advertised.size(); i--) {
                TerrainRange entry = candidates.get(i);
                if (entry.cell().distance(position) > OFFER_RADIUS) distant.add(entry);
            }
            Collections.reverse(distant);
        }
        candidates = distant;
        announce.accept(Collections.unmodifiableList(nearby));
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
