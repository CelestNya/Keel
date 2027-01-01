package dev.keel.netty;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.*;

class TrafficTableTest {
    private static final TrafficTable.Labels LABELS = (key, args) -> {
        if ("keel.traffic.compact_saved".equals(key)) return "Saved " + args[0];
        if ("keel.traffic.compact_extra".equals(key)) return "Extra " + args[0];
        return key.substring(key.lastIndexOf('.') + 1);
    };

    private static TrafficWindow window(long start, long end) {
        TrafficWindow window = new TrafficWindow();
        window.sample(1000, start);
        window.sample(2000, end);
        return window;
    }

    @Test void tcpAccountsForBothDirectionsBatchBoundariesAndDelayedAcks() {
        NetworkTraffic ip = new NetworkTraffic(new InetSocketAddress("192.0.2.1", 25565));
        assertEquals("IPv4", ip.family());
        assertEquals(0, ip.tcpBytes(0, 0));
        ip.readComplete(10);
        ip.readComplete(10); // Empty reads must not create packets.
        ip.readComplete(20);
        ip.flush(5);
        assertEquals(25 + 5 * 40, ip.tcpBytes(20, 5));
        ip.vanillaRx.add(null, 1461, 1);
        ip.vanillaRx.add(null, 1, 1);
        ip.vanillaTx.add(null, 5, 1);
        assertEquals(1467 + 7 * 40, ip.vanillaBytes(1462, 5));
        assertEquals(1000 + 3 * 28, ip.quicBytes(1000, 3));

        NetworkTraffic v6 = new NetworkTraffic(new InetSocketAddress("2001:db8::1", 25565));
        assertEquals("IPv6", v6.family());
        assertEquals(1440 + 2 * 60, v6.tcpBytes(1440, 0));
        assertEquals(1441 + 3 * 60, v6.tcpBytes(1441, 0));
        assertEquals(1000 + 3 * 48, v6.quicBytes(1000, 3));
    }

    @Test void windowsLoopbackUsesLargeSegmentsAndImmediateAcksOnlyForLocalPeers() {
        NetworkTraffic local = new NetworkTraffic(new InetSocketAddress("::1", 25565), true);
        assertEquals(65475 + 120, local.tcpBytes(65475, 0));
        assertEquals(65476 + 240, local.tcpBytes(65476, 0));
        NetworkTraffic lan = new NetworkTraffic(new InetSocketAddress("192.0.2.5", 25565), true);
        assertEquals(1461 + 120, lan.tcpBytes(1461, 0));
        NetworkTraffic other = new NetworkTraffic(new InetSocketAddress("127.0.0.1", 25565), false);
        assertEquals(1461 + 120, other.tcpBytes(1461, 0));
    }

    @Test void windowsUsesLocalTcpForAssignedInterfaceAddresses() throws Exception {
        boolean checked = false;
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                if (address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isMulticastAddress()) continue;
                InetSocketAddress peer = new InetSocketAddress(address, 25565);
                NetworkTraffic local = new NetworkTraffic(peer, true);
                int header = address instanceof Inet6Address ? 60 : 40;
                int mss = 65535 - header;
                local.vanillaRx.add(null, mss, 1);
                local.vanillaTx.add(null, mss + 1, 1);
                long payload = 2L * mss + 1;
                assertEquals(payload + 6L * header, local.vanillaBytes(mss, mss + 1));
                assertEquals(payload + 6L * header, local.tcpBytes(mss, mss + 1));
                assertEquals(1500 + 3L * header, new NetworkTraffic(peer, false).tcpBytes(1500, 0));
                checked = true;
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(checked, "No non-loopback addresses on this host");
    }

    @Test void windowsFallsBackToRemoteTcpForUnknownPeers() {
        for (InetSocketAddress peer : new InetSocketAddress[]{
                InetSocketAddress.createUnresolved("unknown.invalid", 25565),
                new InetSocketAddress("0.0.0.0", 25565), new InetSocketAddress("224.0.0.1", 25565),
                new InetSocketAddress("::", 25565), new InetSocketAddress("2001:db8::5", 25565)}) {
            int header = peer.getAddress() instanceof Inet6Address ? 60 : 40;
            assertEquals(1500 + 3L * header, new NetworkTraffic(peer, true).tcpBytes(1500, 0));
        }
    }

    @Test void vanillaBaselineIsIndependentOfTransportReadAndFlushBoundaries() {
        for (int batch : new int[]{1, 2, 10}) {
            EmbeddedChannel ch = new EmbeddedChannel();
            try {
                KeelSession.activate(ch, 0);
                ConnectionMetrics metrics = ConnectionMetrics.install(ch, false);
                TrafficMonitor monitor = new TrafficMonitor(TrafficMonitor.Mode.DETAILED);
                monitor.sample(metrics, false, 1000);
                for (int i = 1; i <= 10; i++) {
                    metrics.packetReceived("block_update", Unpooled.EMPTY_BUFFER, 0, 23);
                    metrics.packetSent("move_player_pos", Unpooled.EMPTY_BUFFER, 0, 15);
                    if (i % batch == 0) {
                        ch.writeInbound(Unpooled.buffer().writeZero(batch));
                        ch.writeOutbound(Unpooled.buffer().writeZero(batch));
                    }
                }
                monitor.sample(metrics, false, 2000);
                assertEquals(400 + 30 * 40, metrics.network().vanillaBytes(
                        metrics.vanillaBytesReceived(), metrics.vanillaBytesSent()));
                monitor.layout(LABELS, metrics);
                assertEquals("1.17 KiB/s", monitor.table().row(10).cell(1));
            } finally {
                ch.finishAndReleaseAll();
            }
        }
    }

    @Test void overheadAndTotalSavingsUseTheirOwnBaselines() {
        TrafficTable table = new TrafficTable();
        table.network(LABELS, "IPv4", "QUIC", true, window(0, 750), window(0, 1000),
                600, 600, 900, 900);
        assertEquals("vanilla_tcp", table.row(0).cell(1));
        assertEquals("100 B/s", table.row(1).cell(1));
        assertEquals("150 B/s", table.row(1).cell(2));
        assertEquals("-50.0%", table.row(1).cell(3));
        assertEquals(0xffffaa00, table.row(1).color(3));
        assertEquals("0.006 Mbps", table.row(2).cell(2));
        assertEquals("25.0%", table.row(2).cell(3));
        assertEquals("150 B", table.row(3).cell(2));
        assertEquals("25.0%", table.row(4).cell(3));
        assertEquals("total_saved", table.row(5).cell(0));
        assertEquals(0xff55ff55, table.row(5).color(0));
        table.clear();
        table.network(LABELS, "IPv4", "QUIC", true, window(0, 50), window(0, 0),
                200, 200, 0, 0);
        assertEquals("-", table.row(1).cell(2));
        assertEquals("-", table.row(1).cell(3));
        assertEquals("-", table.row(3).cell(2));
        assertEquals("50 B", table.row(4).cell(2));
        assertEquals(5, table.size());
    }

    @Test void personalSavingsIncludeOverheadEvenWhenItReversesStreamSavings() {
        TrafficTable table = new TrafficTable();
        TrafficTable.Labels values = (key, args) -> args.length == 0 ? key : key + " " + args[0];
        table.network(values, "IPv6", "QUIC", true, window(0, 750), window(0, 1000),
                600, 600, 900, 900);
        assertEquals("keel.traffic.total_saved", table.row(5).cell(0));
        assertEquals("250 B", table.row(5).cell(1));
        assertEquals(0xff55ff55, table.row(5).color(1));
        table.clear();
        table.network(values, "IPv6", "QUIC", true, window(0, 1100), window(0, 1000),
                600, 600, 900, 900);
        assertEquals("keel.traffic.total_extra", table.row(5).cell(0));
        assertEquals("100 B", table.row(5).cell(1));
        assertEquals(0xffffaa00, table.row(5).color(1));
        assertEquals(0xffffaa00, table.row(5).color(0));
        table.clear();
        table.network(values, "IPv6", "QUIC", true, window(0, 500), window(0, 1000),
                600, 600, 900, 900);
        assertEquals(5, table.size());
    }

    @Test void tcpHudCyclesImmediatelyWithoutResettingSamples() {
        for (boolean optimized : new boolean[]{false, true}) {
            EmbeddedChannel ch = new EmbeddedChannel();
            try {
                if (optimized) KeelSession.activate(ch, 0);
                ConnectionMetrics metrics = ConnectionMetrics.install(ch, false);
                TrafficMonitor monitor = new TrafficMonitor();
                monitor.sample(metrics, false, 1000);
                metrics.packetReceived("test", Unpooled.EMPTY_BUFFER, 0, 99);
                ch.writeInbound(Unpooled.wrappedBuffer(new byte[50]));
                monitor.sample(metrics, false, 2000);
                TrafficTable table = monitor.table();
                assertEquals(TrafficMonitor.Mode.OFF, monitor.mode());
                monitor.layout(LABELS, metrics);
                assertEquals(0, table.size());

                monitor.cycleMode();
                assertEquals(TrafficMonitor.Mode.COMPACT, monitor.mode());
                monitor.layout(LABELS, metrics, new ServerTraffic.Snapshot(2, 1, 80, 120, 100, 300, 500, 1000));
                assertEquals(optimized ? 3 : 2, table.size());
                assertEquals(optimized ? "Keel TCP" : "Vanilla TCP", table.row(0).cell(0));
                assertEquals("network_bandwidth", table.row(1).cell(0));
                assertEquals(optimized ? "0.001 Mbps (Saved 27.8%)" : "0.001 Mbps", table.row(1).cell(1));
                if (optimized) {
                    assertEquals("total_saved", table.row(2).cell(0));
                    assertEquals("50 B (Saved 27.8%)", table.row(2).cell(1));
                }
                table.measure(String::length);
                assertTrue(table.row(1).x(1) > table.row(1).x(0) + table.row(1).cell(0).length());

                monitor.cycleMode();
                assertEquals(TrafficMonitor.Mode.DETAILED, monitor.mode());
                assertEquals(0, table.size());
                monitor.layout(LABELS, metrics);
                int header = optimized ? 9 : 10;
                assertEquals("0.001 Mbps", table.row(header + 2).cell(2));
                assertEquals("tcp_payload", table.row(header - 1).cell(0));
                assertEquals(optimized ? "Keel TCP" : "vanilla_tcp", table.row(header).cell(2));
                assertEquals("80 B/s", table.row(header + 1).cell(2));
                assertEquals("130 B", table.row(header + 4).cell(2));
                assertEquals(optimized ? "180 B" : "", table.row(header + 4).cell(1));
                assertEquals(optimized ? "27.8%" : "", table.row(header + 4).cell(3));
                assertEquals(15, table.size());
                assertEquals(optimized ? "total_saved" : "network_total", table.row(14).cell(0));
                monitor.sample(metrics, false, 9000);
                monitor.layout(LABELS, metrics);
                assertEquals("0 B/s", table.row(header + 1).cell(2));
                assertEquals("130 B", table.row(header + 4).cell(2));
                monitor.cycleMode();
                assertEquals(TrafficMonitor.Mode.OFF, monitor.mode());
                assertEquals(0, table.size());
                monitor.cycleMode();
                assertEquals(TrafficMonitor.Mode.COMPACT, monitor.mode());
                monitor.layout(LABELS, metrics);
                assertEquals("0.000 Mbps", table.row(1).cell(1));
                if (optimized) assertEquals("50 B (Saved 27.8%)", table.row(2).cell(1));
            } finally {
                ch.finishAndReleaseAll();
            }
        }
    }

    @Test void ratesAndTotalsUseTheSameBaselineAndHighlightExtraTraffic() {
        TrafficTable table = new TrafficTable();
        table.streams(LABELS, true, window(0, 500), window(0, 250), window(1000, 2000), window(100, 300));
        assertEquals(7, table.size());
        assertEquals("50.0%", table.row(1).cell(3));
        assertEquals(0xff55ff55, table.row(1).color(3));
        assertEquals("-25.0%", table.row(2).cell(3));
        assertEquals(0xffffaa00, table.row(2).color(3));
        assertEquals("0.006 Mbps", table.row(3).cell(2));
        assertEquals("75.0%", table.row(4).cell(3));
        assertEquals("250 B", table.row(5).cell(2));
        assertEquals("750 B", table.row(6).cell(2));
    }

    @Test void lanHostSeesRemoteTotalsInsteadOfTheSingleplayerMessage() {
        TrafficMonitor monitor = new TrafficMonitor();
        TrafficTable table = monitor.table();
        monitor.sample(null, true, 0);
        monitor.cycleMode();
        monitor.layout(LABELS, null);
        assertEquals("Keel: local", table.row(0).cell(0));

        ServerTraffic.Snapshot snapshot = new ServerTraffic.Snapshot(2, 1, 80, 120, 100, 300, 500, 1000);
        monitor.layout(LABELS, null, snapshot);
        assertEquals(3, table.size());
        assertEquals("server", table.row(0).cell(0));
        assertEquals("0.004 Mbps (Saved 50.0%)", table.row(1).cell(1));
        assertEquals("200 B (Saved 50.0%)", table.row(2).cell(1));
        monitor.cycleMode();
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

    @Test void compactSavingsCompareRateAndTotalIndependentlyAndSkipUndefinedPercentages() {
        TrafficTable table = new TrafficTable();
        table.server(LABELS, new ServerTraffic.Snapshot(1, 1, 50, 75, 80, 20, 750, 1000), true);
        assertEquals("0.006 Mbps (Saved 25.0%)", table.row(1).cell(1));
        assertEquals(0xff55ff55, table.row(1).color(1));
        assertEquals("extra", table.row(2).cell(0));
        assertEquals("25 B (Extra 25.0%)", table.row(2).cell(1));
        assertEquals(0xffffaa00, table.row(2).color(1));
        table.clear();
        table.server(LABELS, new ServerTraffic.Snapshot(1, 1, 50, 25, 80, 20, 1500, 1000), true);
        assertEquals("0.012 Mbps (Extra 50.0%)", table.row(1).cell(1));
        assertEquals(0xffffaa00, table.row(1).color(1));
        assertEquals("25 B (Saved 25.0%)", table.row(2).cell(1));
        table.clear();
        table.server(LABELS, new ServerTraffic.Snapshot(0, 0, 0, 0, 0, 0, 0, 0), true);
        assertEquals("0.000 Mbps", table.row(1).cell(1));
        assertEquals("0 B", table.row(2).cell(1));
    }

    @Test void serverSectionAppendsWeightedSavingsToThePersonalTable() {
        TrafficTable table = new TrafficTable();
        table.streams(LABELS, true, window(0, 10), window(0, 20), window(0, 20), window(0, 40));
        table.server(LABELS, new ServerTraffic.Snapshot(3, 2, 80, 120, 100, 300, 500, 1000));
        table.measure(String::length);
        assertEquals("50.0%", table.row(6).cell(3));
        assertEquals("server", table.row(7).cell(0));
        assertEquals("0.004 Mbps", table.row(9).cell(2));
        assertEquals("20.0%", table.row(10).cell(3));
        assertEquals("60.0%", table.row(11).cell(3));
        assertEquals("50.0%", table.row(12).cell(3));
        assertEquals("reduced", table.row(13).cell(0));
        assertTrue(table.scale(320, 120) < 1);
    }

    @Test void alignSummaryValuesAndSeparateRatesFromSessionTotals() {
        TrafficTable table = new TrafficTable();
        table.streams(LABELS, true, window(0, 10), window(0, 20), window(0, 20), window(0, 40));
        table.network(LABELS, "IPv6", "QUIC", true, window(0, 80), window(0, 200), 30, 30, 60, 60);
        table.server(LABELS, new ServerTraffic.Snapshot(2, 1, 80, 120, 100, 300, 500, 1000));
        table.measure(String::length);
        assertEquals(TrafficTable.LINE, table.row(3).y() - table.row(2).y());
        assertEquals(TrafficTable.LINE + 2, table.row(4).y() - table.row(3).y());
        assertEquals(TrafficTable.LINE + 2, table.row(10).y() - table.row(9).y());
        assertEquals(TrafficTable.LINE + 3, table.row(13).y() - table.row(12).y());
        for (int i = 0; i < table.size(); i++) assertEquals(table.row(0).width(), table.row(i).width());
        for (int i : new int[]{12, 19}) {
            TrafficTable.Row summary = table.row(i);
            assertEquals(2, summary.columns());
            assertEquals(table.row(12).width(), summary.width());
            assertEquals(summary.width() + 4, summary.x(1) + summary.cell(1).length());
        }
    }

    @Test void longVanillaNoticeKeepsTheOnlyVisibleValueColumnAtTheRightEdge() {
        TrafficTable table = new TrafficTable();
        table.streams((key, args) -> key.endsWith(".tcp") ? "A longer localized vanilla connection notice" : "x",
                false, window(0, 10), window(0, 20), window(0, 10), window(0, 20));
        table.measure(String::length);
        TrafficTable.Row value = table.row(1);
        assertEquals(table.row(7).width(), value.width());
        assertEquals(value.width() + 4, value.x(2) + value.cell(2).length());
        table.measure(s -> 2 * s.length());
        assertEquals(value.width() + 4, value.x(2) + 2 * value.cell(2).length());
    }

    @Test void commonRateAndSavingsChangesKeepColumnsInPlace() {
        TrafficTable table = new TrafficTable();
        int width = 0;
        for (long bytes : new long[]{0, 125, 4096, 110000}) {
            table.clear();
            table.streams(LABELS, true, window(0, bytes), window(0, 0), window(0, 125000), window(0, 0));
            table.measure(String::length);
            if (bytes == 0) width = table.row(0).width();
            assertEquals(width, table.row(0).width());
        }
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
        TrafficMonitor monitor = new TrafficMonitor(TrafficMonitor.Mode.DETAILED);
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

    @Test void tableIncludesHiddenSamplesAndResetsWhenReconnecting() {
        EmbeddedChannel first = new EmbeddedChannel(), second = new EmbeddedChannel();
        try {
            TrafficMonitor monitor = new TrafficMonitor();
            ConnectionMetrics a = ConnectionMetrics.install(first, false);
            ConnectionMetrics b = ConnectionMetrics.install(second, false);
            monitor.sample(a, false, 1000);
            first.writeInbound(Unpooled.wrappedBuffer(new byte[500]));
            monitor.sample(a, false, 2000);
            monitor.cycleMode();
            monitor.cycleMode();
            monitor.layout(LABELS, a);
            assertEquals("500 B/s", monitor.table().row(2).cell(2));
            monitor.sample(a, false, 2001);
            assertTrue(monitor.table().size() > 0);
            monitor.sample(b, false, 2002);
            assertEquals(0, monitor.table().size());
            monitor.layout(LABELS, b);
            assertEquals("0 B/s", monitor.table().row(2).cell(2));
            assertEquals("0 B", monitor.table().row(7).cell(2));
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
        }
    }
}
