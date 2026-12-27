package dev.keel.netty;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.*;

class TrafficTableTest {
    private static final TrafficTable.Labels LABELS = (key, args) -> key.substring(key.lastIndexOf('.') + 1);

    private static TrafficWindow window(long start, long end) {
        TrafficWindow window = new TrafficWindow();
        window.sample(1000, start);
        window.sample(2000, end);
        return window;
    }

    @Test void ratesAndTotalsUseTheSameBaselineAndHighlightExtraTraffic() {
        TrafficTable table = new TrafficTable();
        table.streams(LABELS, true, window(0, 500), window(0, 250), window(1000, 2000), window(100, 300));
        assertEquals(8, table.size());
        assertEquals("50.0%", table.row(1).cell(3));
        assertEquals(0xff55ff55, table.row(1).color(3));
        assertEquals("-25.0%", table.row(2).cell(3));
        assertEquals(0xffffaa00, table.row(2).color(3));
        assertEquals("0.006 Mbps", table.row(3).cell(2));
        assertEquals("75.0%", table.row(4).cell(3));
        assertEquals("250 B", table.row(5).cell(2));
        assertEquals("750 B", table.row(6).cell(2));
        assertEquals("reduced", table.row(7).cell(0));
    }

    @Test void lanHostSeesRemoteTotalsInsteadOfTheSingleplayerMessage() {
        TrafficMonitor monitor = new TrafficMonitor();
        TrafficTable table = monitor.table();
        monitor.sample(null, true, 0);
        monitor.layout(LABELS, null);
        assertEquals("Keel: local", table.row(0).cell(0));

        ServerTraffic.Snapshot snapshot = new ServerTraffic.Snapshot(2, 1, 80, 120, 100, 300, 500, 1000);
        monitor.layout(LABELS, null, snapshot);
        assertEquals(7, table.size());
        assertEquals("server", table.row(0).cell(0));
        assertEquals("0.004 Mbps", table.row(2).cell(2));
        assertEquals("80 B", table.row(3).cell(2));
        assertEquals("120 B", table.row(4).cell(2));
        assertEquals("50.0%", table.row(5).cell(3));

        monitor.layout(LABELS, null, null);
        assertEquals(1, table.size());
        assertEquals("Keel: local", table.row(0).cell(0));
        monitor.sample(null, false, 1000);
        monitor.layout(LABELS, null, snapshot);
        assertEquals("Keel: waiting", table.row(0).cell(0));
    }

    @Test void serverSectionAppendsWeightedSavingsToThePersonalTable() {
        TrafficTable table = new TrafficTable();
        table.streams(LABELS, true, window(0, 10), window(0, 20), window(0, 20), window(0, 40));
        table.server(LABELS, new ServerTraffic.Snapshot(3, 2, 80, 120, 100, 300, 500, 1000));
        table.measure(String::length);
        assertEquals("50.0%", table.row(6).cell(3));
        assertEquals("server", table.row(8).cell(0));
        assertEquals("0.004 Mbps", table.row(10).cell(2));
        assertEquals("20.0%", table.row(11).cell(3));
        assertEquals("60.0%", table.row(12).cell(3));
        assertEquals("50.0%", table.row(13).cell(3));
        assertEquals("reduced", table.row(14).cell(0));
        assertTrue(table.scale(320, 120) < 1);
    }

    @Test void alignVariableWidthDigitsAndFitSmallWindows() {
        TrafficTable table = new TrafficTable();
        table.message("Keel (QUIC)");
        table.streams((k, args) -> "原版预估", true, window(0, 1), window(0, 1111111), window(0, 0), window(0, 123));
        ToIntFunction<String> font = text -> text.chars().map(c -> c > 127 ? 10 : c == '1' ? 3 : 6).sum();
        table.measure(font);
        assertEquals("-", table.row(2).cell(3));
        for (int i = 1; i <= 7; i++) {
            TrafficTable.Row row = table.row(i);
            int right = 4 + font.applyAsInt(row.cell(0));
            for (int j = 1; j < 4; j++) {
                assertTrue(row.x(j) >= right + 9);
                right = row.x(j) + font.applyAsInt(row.cell(j));
                assertEquals(table.row(1).x(j) + font.applyAsInt(table.row(1).cell(j)), right);
            }
            assertEquals(row.width() + 4, right);
        }
        assertEquals(1f, table.scale(800, 480));
        assertTrue(table.scale(128, 64) < 1 && table.scale(128, 64) > 0);
        assertEquals(0, table.scale(0, 0));
        table.measure(String::length);
        assertEquals(4, table.row(1).x(0));
    }

    @Test void fallbackAndLocalSessionsDoNotClaimSavings() {
        TrafficMonitor monitor = new TrafficMonitor();
        monitor.sample(null, true, 1000);
        monitor.layout(LABELS, null);
        TrafficTable table = monitor.table();
        assertEquals("Keel: local", table.row(0).cell(0));
        monitor.sample(null, false, 1001);
        monitor.layout(LABELS, null);
        assertEquals("Keel: waiting", table.row(0).cell(0));
        table.clear();
        table.streams(LABELS, false, window(0, 1), window(0, 2), window(0, 3), window(0, 4));
        assertEquals("tcp", table.row(7).cell(0));
        for (int i = 0; i < 7; i++) {
            assertEquals("", table.row(i).cell(1));
            assertEquals("", table.row(i).cell(3));
        }
    }

    @Test void debugAndTableShareHiddenSamplesAndResetWhenReconnecting() {
        EmbeddedChannel first = new EmbeddedChannel(), second = new EmbeddedChannel();
        try {
            TrafficMonitor monitor = new TrafficMonitor();
            ConnectionMetrics a = ConnectionMetrics.install(first, false);
            ConnectionMetrics b = ConnectionMetrics.install(second, false);
            monitor.sample(a, false, 1000);
            first.writeInbound(Unpooled.wrappedBuffer(new byte[500]));
            monitor.sample(a, false, 2000);
            monitor.layout(LABELS, a);
            assertEquals("500 B/s", monitor.table().row(2).cell(2));
            List<String> debug = new ArrayList<>();
            monitor.sample(a, false, 2001);
            monitor.debug(debug, (key, args) -> args[1].toString(), a);
            assertEquals("500 B/s", debug.get(1));
            assertTrue(monitor.table().size() > 0);
            monitor.sample(b, false, 2002);
            assertEquals(0, monitor.table().size());
            monitor.layout(LABELS, b);
            assertEquals("0 B/s", monitor.table().row(2).cell(2));
            assertEquals("0 B", monitor.table().row(7).cell(2));
            debug.clear();
            monitor.debug(debug, LABELS, a);
            assertTrue(debug.isEmpty());
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
        }
    }
}
