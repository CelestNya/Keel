package dev.keel.mc.metrics;

import net.minecraft.network.protocol.Packet;

/** Stable names for packet types, used as metric and trace keys. */
public final class PacketNames {
    private PacketNames() {
    }

    /** The packet type's path for vanilla packets, e.g. {@code level_chunk_with_light}; the full id otherwise. */
    public static String of(Packet<?> packet) {
        //? if !packettypes {
        /*return LegacyPacketNames.of(packet);
        *///?} else {
        var id = packet.type().id();
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
        //?}
    }
}
