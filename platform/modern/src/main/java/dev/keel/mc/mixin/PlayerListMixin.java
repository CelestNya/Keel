package dev.keel.mc.mixin;

import dev.keel.netty.ConnectionMetrics;
import dev.keel.netty.ServerTraffic;
import dev.keel.netty.TrafficFeed;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.TimeUnit;

/** Keep cumulative totals scoped to one server, independent of who is viewing the HUD. */
@Mixin(PlayerList.class)
abstract class PlayerListMixin implements ServerTraffic.Source {
    // Only immutable samples cross from the server thread to the integrated host.
    @Unique private volatile ServerTraffic.Snapshot keel$hostSnapshot;

    @Override public ServerTraffic.Snapshot keel$hostTraffic() {
        return keel$hostSnapshot;
    }

    @Unique private final ServerTraffic keel$traffic = new ServerTraffic();
    @Unique private long keel$nextSample;

    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void keel$join(Connection connection, ServerPlayer player,
                           //? if configuration {
                           net.minecraft.server.network.CommonListenerCookie cookie,
                           //?}
                           CallbackInfo ci) {
        keel$traffic.joined(ConnectionMetrics.of(((ConnectionAccessor) connection).keel$channel()));
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void keel$publish(CallbackInfo ci) {
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        if (keel$nextSample != 0 && now < keel$nextSample) return;
        keel$nextSample = now + 1000;
        var snapshot = keel$traffic.sample(now);
        var list = (PlayerList) (Object) this;
        var server = list.getServer();
        keel$hostSnapshot = !server.isDedicatedServer() && server.isPublished() ? snapshot : null;
        for (var player : list.getPlayers()) {
            var connection = ((ServerListenerAccessor) player.connection).keel$connection();
            if (connection.isMemoryConnection()) continue;
            // On some versions isOp also grants access to every LAN guest when commands are enabled.
            //? if nameandid {
            /*boolean op = list.getOps().get(player.nameAndId()) != null;
            *///?} else {
            boolean op = list.getOps().get(player.getGameProfile()) != null;
            //?}
            TrafficFeed.publish(((ConnectionAccessor) connection).keel$channel(), op, snapshot);
        }
    }
}
