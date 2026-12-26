package dev.keel.netty.benchmark;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.io.Closeable;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.Arrays;
import java.util.Locale;

/** Opt-in local test server measurements. Full collections bracket, not overlap, the timed load. */
final class ServerSample implements Closeable {
    private final JMXConnector connector;
    private final MBeanServerConnection server;
    private final MemoryMXBean memory;
    private final ObjectName minecraft = new ObjectName("net.minecraft.server:type=Server");
    private final ObjectName os = new ObjectName(ManagementFactory.OPERATING_SYSTEM_MXBEAN_NAME);
    private long[] before;
    private long heap;
    private long cpu;
    private long start;

    static ServerSample connect() throws Exception {
        String url = System.getProperty("keel.probe.jmx");
        return url == null ? null : new ServerSample(new JMXServiceURL(url));
    }

    private ServerSample(JMXServiceURL address) throws Exception {
        connector = JMXConnectorFactory.connect(address);
        try {
            server = connector.getMBeanServerConnection();
            memory = ManagementFactory.newPlatformMXBeanProxy(server, ManagementFactory.MEMORY_MXBEAN_NAME,
                    MemoryMXBean.class);
            if (!server.isRegistered(minecraft)) throw new IllegalStateException("Set enable-jmx-monitoring=true");
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    void start() throws Exception {
        memory.gc();
        heap = memory.getHeapMemoryUsage().getUsed();
        before = (long[]) server.getAttribute(minecraft, "tickTimes");
        cpu = (Long) server.getAttribute(os, "ProcessCpuTime");
        start = System.nanoTime();
    }

    void report() throws Exception {
        long elapsed = System.nanoTime() - start;
        long cpuDelta = (Long) server.getAttribute(os, "ProcessCpuTime") - cpu;
        long[] ticks = (long[]) server.getAttribute(minecraft, "tickTimes");
        memory.gc();
        long retained = memory.getHeapMemoryUsage().getUsed() - heap;
        int count = 0;
        for (int i = 0; i < ticks.length; i++) {
            if (ticks[i] != before[i]) ticks[count++] = ticks[i];
        }
        Arrays.sort(ticks, 0, count);
        System.out.printf(Locale.ROOT, "server_ms=%d cpu_ms=%d heap_delta=%d tick_samples=%d mspt_p95=%.3f%n",
                elapsed / 1000000, cpuDelta / 1000000, retained, count,
                count == 0 ? Double.NaN : ticks[(int) Math.ceil(count * 0.95) - 1] / 1e6);
    }

    @Override public void close() throws IOException {
        connector.close();
    }
}
