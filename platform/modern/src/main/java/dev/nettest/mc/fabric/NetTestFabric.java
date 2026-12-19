package dev.nettest.mc.fabric;

import dev.nettest.mc.NetTestMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Fabric entrypoint. */
public final class NetTestFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        FabricLoader loader = FabricLoader.getInstance();
        NetTestMod.initialize(loader.getConfigDir(), loader.getGameDir());
    }
}
