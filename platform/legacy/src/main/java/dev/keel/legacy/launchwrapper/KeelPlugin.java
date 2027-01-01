package dev.keel.legacy.launchwrapper;

//? if cpwfml {
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
//?} else {
/*import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
*///?}

import dev.ascherslink.legacy.config.StartupDefaults;

import java.util.Map;

@IFMLLoadingPlugin.MCVersion(Versions.MINECRAFT)
@IFMLLoadingPlugin.TransformerExclusions("dev.keel.legacy.launchwrapper.")
@IFMLLoadingPlugin.SortingIndex(1001)
public final class KeelPlugin implements IFMLLoadingPlugin {
    static {
        // Coremods load before FMLNetworkHandler, whose static init reads this property (default 30s).
        StartupDefaults.applyReadTimeoutFallback();
    }

    @Override public String[] getASMTransformerClass() {
        //? if cpwfml {
        return new String[] { "dev.keel.legacy.launchwrapper.NetworkTransformer",
                "dev.ascherslink.legacy.asm.AschersLinkTransformer",
                "dev.aschers.splash.ALSplashTransformer" };
        //?} else {
        /*return new String[] { "dev.keel.legacy.launchwrapper.NetworkTransformer",
                "dev.ascherslink.legacy.asm.AschersLinkTransformer" };*///?}
    }
    @Override public String getModContainerClass() { return null; }
    @Override public String getSetupClass() { return null; }
    @Override public void injectData(Map<String, Object> data) {
        // Repeated call is harmless and covers loaders that construct plugins without class init first.
        StartupDefaults.applyReadTimeoutFallback();
    }
    @Override public String getAccessTransformerClass() { return null; }
}
