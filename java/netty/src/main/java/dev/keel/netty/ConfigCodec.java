package dev.keel.netty;

import dev.keel.core.config.ConfigMessage;
import dev.keel.core.config.ConfigMessage.Action;
import dev.keel.core.config.ConfigOption;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;

/** Minecraft VarInts and UTF-8 strings, shared across both generations of Netty. */
public final class ConfigCodec {
    public static final String CHANNEL = "keel:config_v1";
    private static final ConfigOption[] OPTIONS = ConfigOption.values();
    private static final Action[] ACTIONS = Action.values();

    private ConfigCodec() {}

    public static ConfigMessage read(ByteBuf in) {
        int action = index(in, ACTIONS.length);
        ConfigMessage result = new ConfigMessage(ACTIONS[action], in.readLong(), readMap(in), readMap(in));
        if (in.isReadable()) throw new DecoderException("Trailing configuration data");
        return result;
    }

    private static int index(ByteBuf in, int limit) {
        int id = in.readUnsignedByte();
        if (id >= limit) throw new DecoderException("Invalid configuration index");
        return id;
    }

    private static Map<ConfigOption, String> readMap(ByteBuf in) {
        int count = index(in, OPTIONS.length + 1);
        Map<ConfigOption, String> result = new EnumMap<>(ConfigOption.class);
        for (int i = 0; i < count; i++) {
            ConfigOption key = OPTIONS[index(in, OPTIONS.length)];
            int size = in.readUnsignedByte();
            if (size >= 128) size = (size & 127) | (index(in, 128) << 7);
            // All valid config_v1 values are ASCII. The longest list is 8191 bytes.
            if (size > (key == ConfigOption.CHANNELS ? key.max : 32) || size > in.readableBytes()) {
                throw new DecoderException("Invalid configuration length");
            }
            String value = in.toString(in.readerIndex(), size, StandardCharsets.UTF_8);
            in.skipBytes(size);
            if (result.put(key, value) != null) throw new DecoderException("Duplicate Keel option");
        }
        return result;
    }

    public static void write(ByteBuf out, ConfigMessage message) {
        out.writeByte(message.action.ordinal()).writeLong(message.revision);
        writeMap(out, message.values);
        writeMap(out, message.running);
    }

    private static void writeMap(ByteBuf out, Map<ConfigOption, String> map) {
        out.writeByte(map.size());
        map.forEach((key, value) -> {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.writeByte(key.ordinal());
            if (bytes.length >= 128) out.writeByte(bytes.length | 128).writeByte(bytes.length >>> 7);
            else out.writeByte(bytes.length);
            out.writeBytes(bytes);
        });
    }
}
