package dev.keel.mc.fabric;

import dev.keel.mc.KeelMod;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Fabric entrypoint. */
public final class KeelFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        FabricLoader loader = FabricLoader.getInstance();
        KeelMod.initialize(loader.getConfigDir(), loader.getGameDir());
    }
}
