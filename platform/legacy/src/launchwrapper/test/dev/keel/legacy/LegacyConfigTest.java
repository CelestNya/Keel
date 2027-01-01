package dev.keel.legacy;

import dev.keel.core.config.ConfigMessage;
import dev.keel.core.config.ConfigOption;
import dev.keel.netty.ConfigCodec;
import dev.keel.netty.chunk.ChunkCache;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class LegacyConfigTest {
    private static ByteBuf packet(String channel, long revision) {
        ByteBuf data = Unpooled.buffer();
        data.writeByte(0x80).writeByte(1);
        data.writeByte(channel.length()).writeBytes(channel.getBytes(StandardCharsets.US_ASCII));
        boolean shortLength = LegacyPackets.TERRAIN == ChunkCache.Format.ANVIL;
        int size = data.writerIndex();
        if (shortLength) data.writeShort(0);
        ConfigCodec.write(data, new ConfigMessage(ConfigMessage.Action.EDIT, revision,
                Collections.singletonMap(ConfigOption.PORT, "25566"), Collections.emptyMap()));
        if (shortLength) data.setShort(size, data.writerIndex() - size - 2);
        return data;
    }

    @Test void onlyTheEditorChannelIsConsumedAndTheMailboxIsBounded() {
        LegacyConfigChannel editor = new LegacyConfigChannel();
        ByteBuf first = packet(ConfigCodec.CHANNEL, 13);
        ByteBuf second = packet(ConfigCodec.CHANNEL, 14);
        ByteBuf other = packet("example:status", 15);
        try {
            assertFalse(editor.read(other.slice()));
            assertNull(editor.poll());
            assertTrue(editor.read(first.slice()));
            assertTrue(editor.read(second.slice()));
            ConfigMessage message = editor.poll();
            assertEquals(13, message.revision);
            assertEquals("25566", message.values.get(ConfigOption.PORT));
            assertNull(editor.poll());
            assertTrue(editor.read(second.slice()));
            assertEquals(14, editor.poll().revision);
        } finally {
            first.release();
            second.release();
            other.release();
        }
    }
}
