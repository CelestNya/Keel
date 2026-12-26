package dev.keel.mc.neoforge;

import dev.keel.core.Keel;
import dev.keel.mc.KeelMod;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;

/** NeoForge entrypoint for both physical sides. */
@Mod(Keel.MOD_ID)
public final class KeelNeoForge {
    public KeelNeoForge() {
        KeelMod.initialize(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());
    }
}
