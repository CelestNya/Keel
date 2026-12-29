package dev.keel.netty.chunk;

import dev.keel.netty.chunk.storage.TerrainCell;
import dev.keel.netty.chunk.storage.TerrainRange;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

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

    @Test void lateOfferOmitsPreviouslyReceivedRangesAndKeepsTheRemainingTokenOrder() {
        byte[] data = new byte[2048];
        new Random(42).nextBytes(data);
        TerrainRange received = new TerrainRange(origin.cell(), data.clone());
        TerrainRange next = range(1, 1);
        snapshot.activate(offers::add);
        snapshot.observe(origin.cell(), new byte[][]{data});
        snapshot.load(Arrays.asList(origin, received, next));
        assertEquals(Arrays.asList(origin, next), offers.get(0));
        assertSame(next.data(), snapshot.resolve(-2));
        assertThrows(CorruptedFrameException.class, () -> snapshot.resolve(-3));
    }

    @Test void emptyOfferDoesNotConsumeTheOnlyChanceToAdvertise() {
        byte[] data = new byte[2048];
        new Random(43).nextBytes(data);
        TerrainRange received = new TerrainRange(origin.cell(), data.clone());
        TerrainRange far = range(300, 0);
        snapshot.activate(offers::add);
        snapshot.load(Collections.unmodifiableList(Arrays.asList(received, far)));
        snapshot.observe(origin.cell(), new byte[][]{data});
        assertTrue(offers.isEmpty());
        visit(300, 0);
        assertEquals(Collections.singletonList(far), offers.get(0));
        assertSame(far.data(), snapshot.resolve(-1));
    }

    @Test void diskHitsReuseVerifiedIdsAndRefreshLocationWithoutMovingPinnedTokens() {
        byte[] data = new byte[2048];
        new Random(44).nextBytes(data);
        TerrainRange pinned = new TerrainRange(origin.cell(), data);
        snapshot.activate(offers::add);
        snapshot.load(Collections.singletonList(pinned));
        visit(0, 0);
        snapshot.observe(origin.cell(), new byte[][]{data}, new int[]{-1});
        assertSame(pinned, snapshot.entries().get(0));
        TerrainCell moved = TerrainCell.at(200, 200);
        snapshot.observe(moved, new byte[][]{data}, new int[]{-1});
        TerrainRange latest = snapshot.entries().get(0);
        assertSame(moved, latest.cell());
        assertEquals(pinned.identifier(), latest.identifier());
        assertSame(data, snapshot.resolve(-1));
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
