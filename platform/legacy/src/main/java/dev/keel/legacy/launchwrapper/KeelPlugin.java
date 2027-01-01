package dev.keel.legacy.launchwrapper;

//? if cpwfml {
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
//?} else {
/*import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
*///?}

import java.util.Map;

@IFMLLoadingPlugin.MCVersion(Versions.MINECRAFT)
@IFMLLoadingPlugin.TransformerExclusions("dev.keel.legacy.launchwrapper.")
@IFMLLoadingPlugin.SortingIndex(1001)
public final class KeelPlugin implements IFMLLoadingPlugin {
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
    @Override public void injectData(Map<String, Object> data) {}
    @Override public String getAccessTransformerClass() { return null; }
}
