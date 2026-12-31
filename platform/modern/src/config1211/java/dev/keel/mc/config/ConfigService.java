package dev.keel.mc.config;

import dev.keel.core.config.ConfigOption;
import dev.keel.core.config.ConfigOption.Side;
import dev.keel.core.config.CongestionControl;
import dev.keel.core.log.KeelLog;
import dev.keel.mc.KeelMod;
import dev.keel.mc.chunk.TerrainSource;
import dev.keel.mc.config.ConfigMessage.Action;
import dev.keel.netty.ConnectionMetrics;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.io.IOException;
import java.util.ConcurrentModificationException;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** Permissions always come from the live player, even after the screen has opened. */
public final class ConfigService {
    private ConfigService() {}

    private static boolean authorized(ServerPlayer player) {
        return player.server.isDedicatedServer() && player.hasPermissions(2)
                && player.server.getPlayerList().getOps().get(player.getGameProfile()) != null;
    }

    public static int open(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        // Never send server settings to guests. The LAN host reads its own shared file locally.
        ConfigMessage open = authorized(player)
                ? snapshot(Action.OPEN, Side.SERVER, player.hasPermissions(4))
                : new ConfigMessage(Action.OPEN, 0, Map.of(), Map.of());
        player.connection.send(new ClientboundCustomPayloadPacket(open));
        return 1;
    }

    public static void receive(ServerGamePacketListenerImpl listener, ConfigMessage message) {
        if (message.action() != Action.EDIT || !message.running().isEmpty()) return;
        MinecraftServer server = listener.player.server;
        server.execute(() -> {
            ServerPlayer player = listener.player;
            if (server.getPlayerList().getPlayer(player.getUUID()) != player || player.connection != listener) return;
            ConfigMessage response = authorized(player)
                    ? save(message, Side.SERVER, player.hasPermissions(4), server) : error(Action.DENIED);
            listener.send(new ClientboundCustomPayloadPacket(response));
        });
    }

    private static ConfigMessage error(Action action) {
        return new ConfigMessage(action, -1, Map.of(), Map.of());
    }

    private static String display(ConfigOption option, String value) {
        return option == ConfigOption.CONGESTION
                ? CongestionControl.fromName(value).name().toLowerCase(Locale.ROOT) : value;
    }

    public static ConfigMessage snapshot(Action action, Side scope, boolean owner) {
        var store = KeelMod.store();
        if (store == null) return error(Action.FAILED);
        synchronized (store) {
            var values = new EnumMap<ConfigOption, String>(ConfigOption.class);
            var running = new EnumMap<ConfigOption, String>(ConfigOption.class);
            for (ConfigOption option : ConfigOption.values()) {
                if (!option.allowed(scope, owner)) continue;
                String value = display(option, store.saved().value(option));
                values.put(option, value);
                String current = display(option, store.server().value(option));
                if (scope != Side.CLIENT && !current.equals(value)) running.put(option, current);
            }
            return new ConfigMessage(action, store.revision(), values, running);
        }
    }

    public static ConfigMessage save(ConfigMessage message, Side scope, boolean owner, MinecraftServer server) {
        try {
            var store = KeelMod.store();
            if (store == null) return error(Action.FAILED);
            store.save(message.revision(), scope, owner, message.values());
            if (message.values().containsKey(ConfigOption.TRACE) || message.values().containsKey(ConfigOption.TRACE_LIMIT)) {
                var settings = KeelMod.config().traceEnabled() ? KeelMod.traceSettings() : null;
                ConnectionMetrics.setAutoTrace(settings);
                if (server != null) server.execute(() ->
                        ((TerrainSource) server.getConnection()).keel$metrics().setTrace(settings));
            }
            return snapshot(Action.SAVED, scope, owner);
        } catch (ConcurrentModificationException e) {
            return error(Action.STALE);
        } catch (SecurityException e) {
            return error(Action.DENIED);
        } catch (IllegalArgumentException e) {
            return error(Action.INVALID);
        } catch (IOException e) {
            KeelLog.error("Cannot save Keel configuration", e);
            return error(Action.FAILED);
        }
    }
}
