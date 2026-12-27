package dev.keel.mc.chunk;

import dev.keel.mc.KeelMod;
import dev.keel.netty.chunk.ChunkCache;
import dev.keel.netty.play.PayloadCache;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
//? if configuration {
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
//?}

/** Isolate disk snapshots by virtual host, resolved endpoint, game version and player. */
public final class ChunkLogin {
    private static final AttributeKey<String> SCOPE = AttributeKey.valueOf("keel:chunk_scope");

    private ChunkLogin() {
    }

    public static void observe(Channel channel, Packet<?> packet) {
        if (!KeelMod.config().persistentChunks() && KeelMod.config().publicChannels().isEmpty()) {
            return;
        }
        if (packet instanceof ClientIntentionPacket intent) {
            //? if !configuration {
            /*channel.attr(SCOPE).set(intent.getProtocolVersion() + "/" + intent.getHostName().length() + "/"
                    + intent.getHostName() + "/" + intent.getPort() + "/" + channel.remoteAddress());
            *///?} else {
            channel.attr(SCOPE).set(intent.protocolVersion() + "/" + intent.hostName().length() + "/"
                    + intent.hostName() + "/" + intent.port() + "/" + channel.remoteAddress());
            //?}
        } else if (packet instanceof ServerboundHelloPacket hello) {
            String host = channel.attr(SCOPE).get();
            if (host != null) {
                channel.attr(SCOPE).set(host + "/" + hello.profileId() + "/" + hello.name());
            }
        }
        //? if configuration {
        if (packet instanceof ServerboundLoginAcknowledgedPacket) start(channel);
        //?}
    }

    public static void start(Channel channel) {
        String scope = channel.attr(SCOPE).getAndSet(null);
        if (scope != null) {
            PayloadCache cache = PayloadCache.of(channel);
            if (cache != null) cache.start(channel, KeelMod.chunkDirectory(), scope, KeelMod.config().publicChannels());
            if (KeelMod.config().persistentChunks()) ChunkCache.startPersistence(channel, KeelMod.chunkDirectory(), scope);
        }
    }
}
