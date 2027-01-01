package dev.keel.netty;

import dev.keel.core.config.ConfigMessage;
import dev.keel.core.config.ConfigOption;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigCodecTest {
    @Test void longestListAndEntireSchemaRoundTrip() {
        Map<ConfigOption, String> all = new EnumMap<>(ConfigOption.class);
        for (ConfigOption option : ConfigOption.values()) all.put(option, option.fallback);
        all.put(ConfigOption.CHANNELS, String.join("", Collections.nCopies(ConfigOption.CHANNELS.max, "a")));
        ByteBuf data = Unpooled.buffer();
        try {
            ConfigCodec.write(data, new ConfigMessage(ConfigMessage.Action.OPEN, 4, all, all));
            assertTrue(data.readableBytes() < 32767);
            ConfigMessage copy = ConfigCodec.read(data);
            assertEquals(all, copy.values);
            assertEquals(all, copy.running);
            assertEquals(4, copy.revision);
            assertEquals(ConfigMessage.Action.OPEN, copy.action);
        } finally {
            data.release();
        }
    }

    @Test void invalidIndexesAndTrailingDataAreRejected() {
        ByteBuf data = Unpooled.buffer();
        try {
            data.writeByte(255);
            assertThrows(DecoderException.class, () -> ConfigCodec.read(data));
            data.clear().writeByte(1).writeLong(0).writeByte(1).writeByte(255);
            assertThrows(DecoderException.class, () -> ConfigCodec.read(data));
            data.clear().writeByte(1).writeLong(0).writeByte(0).writeByte(0).writeByte(1);
            assertThrows(DecoderException.class, () -> ConfigCodec.read(data));
        } finally {
            data.release();
        }
    }
}
