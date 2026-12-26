package dev.keel.mc.forge;

import dev.keel.core.Keel;
import dev.keel.mc.KeelMod;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;

/** The Forge FML entrypoint is also used by NeoForge 47 for Minecraft 1.20.1. */
@Mod(Keel.MOD_ID)
public final class KeelForge {
    public KeelForge() {
        KeelMod.initialize(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());
    }
}
