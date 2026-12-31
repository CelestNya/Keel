package dev.keel.mc.chunk;

import dev.keel.core.chunk.TerrainPool;
import dev.keel.netty.ServerMetrics;

/** Implemented by the server connection listener for the lifetime of one server. */
public interface TerrainSource {
    TerrainPool keel$terrainPool();

    ServerMetrics keel$metrics();

    String keel$udpPorts();

    boolean keel$retainVoicePort(int requested, int current);

    int keel$voicePort();

    //? if <1.18 {
    /*java.util.List<net.minecraft.network.Connection> keel$connections();
    *///?}
}
