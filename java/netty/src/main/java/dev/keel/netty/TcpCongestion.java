package dev.keel.netty;

import dev.keel.core.config.CongestionControl;
import dev.keel.core.log.KeelLog;
import io.netty.channel.Channel;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelOption;
import io.netty.channel.socket.SocketChannel;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-socket Linux TCP policy. Never change the listener or a vanilla connection. */
final class TcpCongestion {
    private static final int IPPROTO_TCP = 6;
    private static final int TCP_CONGESTION = 13;
    private static final int TCP_CA_NAME_MAX = 16;
    private static final ChannelOption<ByteBuffer> OPTION = option();
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private TcpCongestion() {}

    // Unix transport is optional, and older game libraries lack raw socket options.
    @SuppressWarnings("unchecked")
    private static ChannelOption<ByteBuffer> option() {
        try {
            if (!"Linux".equalsIgnoreCase(System.getProperty("os.name"))) return null;
            return (ChannelOption<ByteBuffer>) Class.forName("io.netty.channel.unix.RawUnixChannelOption")
                    .asSubclass(ChannelOption.class).getConstructor(String.class, int.class, int.class, int.class)
                    .newInstance("KEEL_TCP_CONGESTION", IPPROTO_TCP, TCP_CONGESTION, TCP_CA_NAME_MAX);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static void apply(Channel socket, CongestionControl controller) {
        if (OPTION == null || !(socket instanceof SocketChannel)) return;
        String requested = controller.tcpName();
        String actual = configure(socket.config(), OPTION, requested);
        if (requested.equals(actual)) {
            KeelLog.debug("Keel TCP congestion control " + actual);
        } else if (REPORTED.compareAndSet(false, true)) {
            KeelLog.info("Keel TCP cannot select " + requested + ", using "
                    + (actual == null ? "system settings" : actual));
        }
    }

    static String configure(ChannelConfig config, ChannelOption<ByteBuffer> option, String requested) {
        String current = null;
        try {
            current = read(config.getOption(option));
            if (current == null || current.equals(requested)) return current;
            // A fresh direct buffer includes the terminating NUL and padding required by Netty.
            ByteBuffer value = ByteBuffer.allocateDirect(TCP_CA_NAME_MAX);
            value.put(requested.getBytes(StandardCharsets.US_ASCII)).rewind();
            if (!config.setOption(option, value)) return current;
            return read(config.getOption(option));
        } catch (RuntimeException | LinkageError unavailable) {
            // The controller may be absent, restricted by the host or locked by the route.
            return current;
        }
    }

    private static String read(ByteBuffer value) {
        if (value == null) return null;
        value.rewind();
        return StandardCharsets.US_ASCII.decode(value).toString().trim();
    }
}
