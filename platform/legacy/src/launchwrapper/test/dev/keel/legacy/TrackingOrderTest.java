package dev.keel.legacy;

import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.netty.KeelSession;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TrackingOrderTest {
    public static class Player {
        public final Object field_71135_a = this;
        public final Object field_147371_a = this;
        public final Channel field_150746_k;
        public final List<Position> field_71129_f = new ArrayList<>();
        public double field_70165_t = -0.5, field_70161_v = 0.5;
        public float field_70177_z = 0;
        public boolean field_194403_g = true;

        Player(Channel channel) { field_150746_k = channel; }
    }

    public static class Position {
        public int field_77276_a = -1;
        public final int field_77275_b;

        Position(int z) { field_77275_b = z; }
    }

    public static class Entry {
        public final Position field_187284_d;
        public final List<Player> field_187283_c;

        Entry(Position position, Player player) {
            field_187284_d = position;
            field_187283_c = Arrays.asList(player);
        }

        public double func_187270_g() {
            int z = field_187284_d.field_77275_b;
            return z * z * 256.0;
        }
    }

    @Test void onlyNegotiatedWatchersInfluencePriority(@TempDir Path game) throws Exception {
        assertTrue(NativeLibrary.load(NativeLibrary.defaultCacheDir()));
        LegacyNetwork.initialize(game);
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            Player player = new Player(channel);
            Position behind = new Position(-4), ahead = new Position(4), here = new Position(0);
            player.field_71129_f.addAll(Arrays.asList(behind, ahead, here));
            TrackingOrder.bulk(player);
            assertEquals(Arrays.asList(behind, ahead, here), player.field_71129_f);
            Entry a = new Entry(behind, player), b = new Entry(ahead, player);
            List<Entry> shared = new ArrayList<>(Arrays.asList(a, b));
            TrackingOrder.shared(shared);
            assertEquals(Arrays.asList(a, b), shared);

            Method activate = KeelSession.class.getDeclaredMethod("activate", Channel.class, int.class);
            activate.setAccessible(true);
            activate.invoke(null, channel, 0);
            TrackingOrder.bulk(player);
            TrackingOrder.shared(shared);
            assertEquals(Arrays.asList(here, ahead, behind), player.field_71129_f);
            assertEquals(Arrays.asList(b, a), shared);
            assertEquals(15000, TrackingOrder.deadline(15000, player), "TCP keeps Minecraft's timeout");
        } finally {
            channel.finish();
        }
    }
}
