package dev.keel.mc.config;

import dev.keel.core.config.ConfigOption;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.Map;

/** Only EDIT may travel to the server. Pending listener values are display-only. */
public record ConfigMessage(Action action, long revision, Map<ConfigOption, String> values,
                            Map<ConfigOption, String> running) implements CustomPacketPayload {
    public enum Action { OPEN, EDIT, SAVED, DENIED, INVALID, STALE, FAILED }
    public static final Type<ConfigMessage> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("keel", "config_v1"));
    public static final StreamCodec<FriendlyByteBuf, ConfigMessage> CODEC =
            CustomPacketPayload.codec(ConfigMessage::write, ConfigMessage::new);

    public ConfigMessage {
        values = Map.copyOf(values);
        running = Map.copyOf(running);
    }

    private ConfigMessage(FriendlyByteBuf buf) {
        this(buf.readEnum(Action.class), buf.readLong(), read(buf), read(buf));
    }

    private static Map<ConfigOption, String> read(FriendlyByteBuf buf) {
        int count = buf.readUnsignedByte();
        if (count > ConfigOption.values().length) throw new DecoderException("Too many Keel options");
        Map<ConfigOption, String> map = new EnumMap<>(ConfigOption.class);
        for (int i = 0; i < count; i++) {
            ConfigOption option = buf.readEnum(ConfigOption.class);
            String value = buf.readUtf(option == ConfigOption.CHANNELS ? option.max : 32);
            if (map.put(option, value) != null) throw new DecoderException("Duplicate Keel option");
        }
        return map;
    }

    private void write(FriendlyByteBuf buf) {
        buf.writeEnum(action).writeLong(revision);
        write(buf, values);
        write(buf, running);
    }

    private static void write(FriendlyByteBuf buf, Map<ConfigOption, String> map) {
        buf.writeByte(map.size());
        map.forEach((key, value) -> buf.writeEnum(key).writeUtf(value));
    }

    @Override public Type<ConfigMessage> type() { return TYPE; }
}
