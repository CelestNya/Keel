//? if =1.21.1 {
package dev.keel.mc;

import dev.keel.core.config.ConfigOption;
import dev.keel.mc.config.ConfigMessage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigMessageTest {
    @Test void fullSnapshotAndPendingValuesRoundTrip() {
        var values = new EnumMap<ConfigOption, String>(ConfigOption.class);
        for (var option : ConfigOption.values()) values.put(option, option.fallback);
        var message = new ConfigMessage(ConfigMessage.Action.OPEN, 123L, values, Map.of(ConfigOption.PORT, "25566"));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ConfigMessage.CODEC.encode(buf, message);
            assertEquals(message, ConfigMessage.CODEC.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test void duplicateKeysAndOversizedFieldsAreRejected() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeEnum(ConfigMessage.Action.EDIT).writeLong(0);
            buf.writeByte(2);
            buf.writeEnum(ConfigOption.PORT).writeUtf("0");
            buf.writeEnum(ConfigOption.PORT).writeUtf("1234");
            assertThrows(DecoderException.class, () -> ConfigMessage.CODEC.decode(buf));
            buf.clear();
            buf.writeEnum(ConfigMessage.Action.EDIT).writeLong(0);
            buf.writeByte(1);
            buf.writeEnum(ConfigOption.CHANNELS).writeUtf("x".repeat(ConfigOption.CHANNELS.max + 1));
            assertThrows(DecoderException.class, () -> ConfigMessage.CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
//?}
