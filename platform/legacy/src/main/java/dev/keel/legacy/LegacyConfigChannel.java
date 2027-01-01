package dev.keel.legacy;

import dev.keel.core.config.ConfigMessage;
import dev.keel.core.log.KeelLog;
import dev.keel.netty.ConfigCodec;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/** One bounded mailbox per connection. Only the owning game thread may process requests. */
final class LegacyConfigChannel {
    private final AtomicReference<ConfigMessage> pending = new AtomicReference<>();

    ConfigMessage poll() { return pending.getAndSet(null); }

    boolean read(ByteBuf data) {
        while (data.isReadable() && data.readByte() < 0) { /* skip packet ID */ }
        int size = ConfigCodec.CHANNEL.length();
        if (data.readableBytes() <= size || data.readUnsignedByte() != size ||
                !ConfigCodec.CHANNEL.equals(data.toString(data.readerIndex(), size, StandardCharsets.US_ASCII))) return false;
        data.skipBytes(size);
        //? if cpwfml {
        /*data.skipBytes(2); // The 1.7 payload has an explicit short length.
        *///?}
        if (pending.get() == null) pending.compareAndSet(null, ConfigCodec.read(data));
        return true;
    }

    static void send(Channel channel, boolean server, ConfigMessage message) {
        if (channel == null || !channel.isActive()) return;
        ByteBuf data = Unpooled.buffer();
        try {
            ConfigCodec.write(data, message);
            Object packet;
            //? if cpwfml {
            /*Class<?> type = Class.forName("net.minecraft.network.play." + (server
                    ? "server.S3FPacketCustomPayload" : "client.C17PacketCustomPayload"));
            byte[] bytes = new byte[data.readableBytes()];
            data.readBytes(bytes);
            packet = type.getConstructor(String.class, byte[].class).newInstance(ConfigCodec.CHANNEL, bytes);
            *///?} else {
            //? if fabric {
            /*Class<?> type = Class.forName(server ? "net.minecraft.class_2658" : "net.minecraft.class_2817");
            Class<?> buffer = Class.forName("net.minecraft.class_2540");
            Class<?> id = Class.forName("net.minecraft.class_2960");
            *///?} else {
            Class<?> buffer = Class.forName("net.minecraft.network.PacketBuffer");
            //? if launchwrapper {
            /*Class<?> type = Class.forName("net.minecraft.network.play." + (server
                    ? "server.SPacketCustomPayload" : "client.CPacketCustomPayload"));
            Class<?> id = String.class;
            *///?} else {
            Class<?> type = Class.forName("net.minecraft.network.play." + (server
                    ? "server.SCustomPayloadPlayPacket" : "client.CCustomPayloadPacket"));
            Class<?> id = Class.forName("net.minecraft.util.ResourceLocation");
            //?}
            //?}
            Object key = id.getConstructor(String.class).newInstance(ConfigCodec.CHANNEL);
            Object payload = buffer.getConstructor(ByteBuf.class).newInstance(data);
            packet = type.getConstructor(id, buffer).newInstance(key, payload);
            //?}
            channel.writeAndFlush(packet);
        } catch (ReflectiveOperationException | RuntimeException e) {
            KeelLog.error("Cannot send Keel settings", e);
        }
    }
}
