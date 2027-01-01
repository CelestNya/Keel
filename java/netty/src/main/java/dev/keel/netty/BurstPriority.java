package dev.keel.netty;

import io.netty.buffer.ByteBuf;

/** Event-loop hint for the next application flush. Never reorder the stream. */
final class BurstPriority {
    private int player = -1;
    private boolean immediate;

    void observe(String type, ByteBuf packet, int index, int length) {
        switch (type) {
            case "player_position":
            case "set_health":
                immediate = true;
                break;
            case "login":
            case "set_entity_motion":
            case "damage_event":
            case "hurt_animation":
                // Skip the packet id. Play login starts with a fixed-width
                // player id, while entity updates use a VarInt on Netty 4.1+.
                int end = index + length;
                int start = index;
                while (index < end && index - start < 4 && packet.getByte(index) < 0) index++;
                if (index == end || packet.getByte(index++) < 0) return;
                if ("login".equals(type)) {
                    player = end - index >= 4 ? packet.getInt(index) : -1;
                } else if (player >= 0) {
                    int id = 0;
                    for (int shift = 0; index < end && shift <= 28; shift += 7) {
                        int b = packet.getUnsignedByte(index++);
                        id |= (b & 127) << shift;
                        if (b < 128) {
                            if (id == player) immediate = true;
                            break;
                        }
                    }
                }
                break;
            default:
                break;
        }
    }

    boolean take() {
        boolean value = immediate;
        immediate = false;
        return value;
    }
}
