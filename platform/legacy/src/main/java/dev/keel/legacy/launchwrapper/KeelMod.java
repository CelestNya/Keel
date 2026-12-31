package dev.keel.legacy.launchwrapper;

import dev.keel.legacy.LegacyNetwork;
//? if cpwfml {
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
//?} else {
/*import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
*///?}

@Mod(modid = "keel", name = "Keel", version = Versions.MOD, useMetadata = true, acceptableRemoteVersions = "*")
public final class KeelMod {
    @Mod.EventHandler public void initialize(FMLPreInitializationEvent event) {
        java.nio.file.Path game = event.getModConfigurationDirectory().toPath().toAbsolutePath().getParent();
        LegacyNetwork.initialize(game);
        dev.ascherslink.legacy.AschersLink.init(game);
    }
}
