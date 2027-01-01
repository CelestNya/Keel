package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BurstPriorityTest {
    @Test void playerUpdatesBypassOnlyTheirOwnFlush() {
        BurstPriority priority = new BurstPriority();
        for (String name : new String[]{"player_position", "set_health"}) {
            priority.observe(name, Unpooled.EMPTY_BUFFER, 0, 0);
            priority.observe("move_entity_pos", Unpooled.EMPTY_BUFFER, 0, 0);
            assertTrue(priority.take());
            assertFalse(priority.take());
        }
    }

    @Test void onlyTheRecipientsMotionAndDamageAreUrgent() {
        BurstPriority priority = new BurstPriority();
        ByteBuf packet = Unpooled.buffer();
        try {
            packet.writeByte(0).writeByte(5).writeInt(300);
            priority.observe("login", packet, 1, 5);
            for (String type : new String[]{"set_entity_motion", "hurt_animation", "damage_event"}) {
                packet.clear().writeByte(0x80).writeByte(1).writeByte(0xac).writeByte(2);
                priority.observe(type, packet, 0, 3);
                assertFalse(priority.take());
                priority.observe(type, packet, 0, 4);
                assertTrue(priority.take());
                packet.setByte(2, 0xad);
                priority.observe(type, packet, 0, 4);
                assertFalse(priority.take());
                assertEquals(0, packet.readerIndex());
                assertEquals(4, packet.writerIndex());
            }
        } finally {
            packet.release();
        }
    }
}
