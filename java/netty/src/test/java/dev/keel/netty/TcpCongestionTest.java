package dev.keel.netty;

import dev.keel.core.config.CongestionControl;
import io.netty.channel.ChannelOption;
import io.netty.channel.DefaultChannelConfig;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class TcpCongestionTest {
    private static final ChannelOption<ByteBuffer> OPTION = ChannelOption.valueOf("test:congestion");

    private static final class SocketConfig extends DefaultChannelConfig {
        String active = "cubic";
        int writes;
        boolean denied;

        SocketConfig() { super(new EmbeddedChannel()); }

        @Override @SuppressWarnings("unchecked")
        public <T> T getOption(ChannelOption<T> option) {
            if (option != OPTION) return super.getOption(option);
            return (T) ByteBuffer.allocate(16).put(active.getBytes(StandardCharsets.US_ASCII));
        }

        @Override public <T> boolean setOption(ChannelOption<T> option, T value) {
            if (option != OPTION) return super.setOption(option, value);
            writes++;
            if (denied) throw new SecurityException("Controller unavailable");
            ByteBuffer bytes = (ByteBuffer) value;
            assertTrue(bytes.isDirect());
            assertEquals(16, bytes.remaining());
            assertEquals(0, bytes.get(15));
            active = StandardCharsets.US_ASCII.decode(bytes).toString().trim();
            return true;
        }
    }

    @Test void onlyChangesTheRequestedSocketAndSkipsRedundantWrites() {
        SocketConfig first = new SocketConfig(), second = new SocketConfig();
        for (CongestionControl controller : new CongestionControl[]{
                CongestionControl.DEFAULT, CongestionControl.BBR, CongestionControl.NEWRENO, CongestionControl.CUBIC}) {
            String name = controller.tcpName();
            assertEquals(name, TcpCongestion.configure(first, OPTION, name));
            assertEquals("cubic", second.active);
        }
        assertEquals(3, first.writes);
        assertEquals("bbr", CongestionControl.DEFAULT.tcpName());
        assertEquals("reno", CongestionControl.NEWRENO.tcpName());
    }

    @Test void restrictedAndUnsupportedSocketsKeepWorking() {
        SocketConfig locked = new SocketConfig();
        locked.denied = true;
        assertEquals("cubic", TcpCongestion.configure(locked, OPTION, "bbr"));
        assertEquals("cubic", locked.active);
        assertNull(TcpCongestion.configure(new DefaultChannelConfig(new EmbeddedChannel()), OPTION, "bbr"));
    }
}
