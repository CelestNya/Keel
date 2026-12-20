package dev.nettest.mc.metrics;

import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceLocation;

/** Stable names for packet types, used as metric and trace keys. */
public final class PacketNames {
    private PacketNames() {
    }

    /** The packet type's path for vanilla packets, e.g. {@code level_chunk_with_light}; the full id otherwise. */
    public static String of(Packet<?> packet) {
        ResourceLocation id = packet.type().id();
        return id.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE) ? id.getPath() : id.toString();
    }
}
