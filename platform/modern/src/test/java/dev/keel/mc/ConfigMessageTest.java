//? if packettypes {
package dev.keel.mc;

import dev.keel.core.config.ConfigOption;
import dev.keel.core.config.ConfigMessage;
import dev.keel.mc.config.ConfigPayload;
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
            ConfigPayload.CODEC.encode(buf, new ConfigPayload(message));
            var result = ConfigPayload.CODEC.decode(buf).message();
            assertEquals(message.action, result.action);
            assertEquals(message.revision, result.revision);
            assertEquals(message.values, result.values);
            assertEquals(message.running, result.running);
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
            assertThrows(DecoderException.class, () -> ConfigPayload.CODEC.decode(buf));
            buf.clear();
            buf.writeEnum(ConfigMessage.Action.EDIT).writeLong(0);
            buf.writeByte(1);
            buf.writeEnum(ConfigOption.CHANNELS).writeUtf("x".repeat(ConfigOption.CHANNELS.max + 1));
            assertThrows(DecoderException.class, () -> ConfigPayload.CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
//?}
