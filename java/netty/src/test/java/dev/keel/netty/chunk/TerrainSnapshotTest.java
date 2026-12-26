package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TerrainSnapshotTest {
    private final TerrainSnapshot snapshot = new TerrainSnapshot();
    private final List<List<TerrainRange>> offers = new ArrayList<>();
    private final TerrainRange origin = range(0, 0);

    private static TerrainRange range(int x, int z) {
        byte[] bytes = new byte[512];
        bytes[0] = (byte) x;
        bytes[1] = (byte) z;
        return new TerrainRange(TerrainCell.at(x, z), bytes);
    }

    private void visit(int x, int z) {
        snapshot.observe(TerrainCell.at(x, z), new byte[0][]);
    }

    @Test
    void regionalTokensRemainPinnedOnTravelAndDimensionChange() {
        TerrainSnapshot regional = new TerrainSnapshot(true);
        regional.activate(offers::add);
        TerrainRange far = range(1000, 10);
        regional.load(Arrays.asList(origin, far));
        regional.observe(origin.cell(), new byte[0][]);
        regional.observe(far.cell(), new byte[0][]);
        regional.changeDimension();
        TerrainRange other = range(-1, 0);
        regional.load(Collections.singletonList(other));
        regional.observe(other.cell(), new byte[0][]);
        assertEquals(3, offers.size());
        assertSame(origin.data(), regional.resolve(-1));
        assertSame(far.data(), regional.resolve(-2));
        assertSame(other.data(), regional.resolve(-3));
        assertThrows(CorruptedFrameException.class, () -> regional.resolve(-4));
    }

    @Test
    void unfamiliarTerrainCostsNothingUntilReentry() {
        snapshot.activate(offers::add);
        snapshot.load(Collections.singletonList(origin));
        for (int x = -1000; x < -16; x++) {
            visit(x, -1);
        }
        assertTrue(offers.isEmpty());
        assertThrows(CorruptedFrameException.class, () -> snapshot.resolve(-1));
        visit(-16, -1);
        visit(0, 0);
        visit(1200, 0);
        assertEquals(1, offers.size());
        assertSame(origin.data(), snapshot.resolve(-1));
    }

    @Test
    void keepsOnlyNearbyIdsInTheOriginalOrderAndPinsThemOnce() {
        TerrainRange far = range(48, 0);
        TerrainRange edge = range(-32, 32);
        snapshot.activate(offers::add);
        snapshot.load(Arrays.asList(far, edge, origin));
        visit(0, 0);
        visit(48, 0);
        snapshot.load(Collections.singletonList(far));
        assertEquals(1, offers.size());
        assertEquals(Arrays.asList(edge, origin), offers.get(0));
        assertSame(edge.data(), snapshot.resolve(-1));
        assertSame(origin.data(), snapshot.resolve(-2));
        assertThrows(CorruptedFrameException.class, () -> snapshot.resolve(-3));
    }

    @Test
    void boundsLargeOffersAndKeepsHighPriorityNeighborsAheadOfDistantCells() {
        List<TerrainRange> entries = new ArrayList<>();
        for (int i = 0; i < TerrainManifest.MAX_ENTRIES; i++) {
            entries.add(range(0, 0));
        }
        TerrainRange neighbor = range(-1, 0);
        entries.add(neighbor);
        entries.add(range(32, 0));
        snapshot.activate(offers::add);
        snapshot.load(entries);
        visit(0, 0);
        assertEquals(TerrainManifest.MAX_ENTRIES, offers.get(0).size());
        assertSame(entries.get(1), offers.get(0).get(0));
        assertSame(neighbor.data(), snapshot.resolve(-TerrainManifest.MAX_ENTRIES));
    }

    @Test
    void delayedDiskReadUsesTheLatestVerifiedPosition() {
        snapshot.activate(offers::add);
        visit(0, 0);
        visit(200, 200);
        TerrainRange latest = range(201, 201);
        snapshot.load(Arrays.asList(origin, latest));
        assertEquals(Collections.singletonList(latest), offers.get(0));
        assertSame(latest.data(), snapshot.resolve(-1));
    }

    @Test
    void lookAheadRingAloneCannotTriggerAnOffer() {
        snapshot.activate(offers::add);
        visit(32, 32);
        snapshot.load(Collections.singletonList(origin));
        assertTrue(offers.isEmpty());
        visit(31, 31);
        assertEquals(1, offers.size());
    }
}
