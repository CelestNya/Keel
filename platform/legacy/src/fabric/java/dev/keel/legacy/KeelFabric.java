package dev.keel.legacy;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class KeelFabric implements ModInitializer {
    @Override public void onInitialize() {
        LegacyNetwork.initialize(FabricLoader.getInstance().getGameDir());
    }
}
