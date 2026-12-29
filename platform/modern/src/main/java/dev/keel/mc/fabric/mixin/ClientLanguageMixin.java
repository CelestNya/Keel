package dev.keel.mc.fabric.mixin;

import dev.keel.core.log.KeelLog;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/** Loader alone does not mount mod assets. Seed defaults before resource packs override them. */
@Mixin(ClientLanguage.class)
abstract class ClientLanguageMixin {
    @ModifyVariable(method = "loadFrom", at = @At("STORE"), ordinal = 0)
    //? if <1.19.4 {
    /*private static Map<String, String> keel$translations(Map<String, String> translations, ResourceManager resources,
            List<net.minecraft.client.resources.language.LanguageInfo> languages) {
        String locale = languages.stream().anyMatch(lang -> "zh_cn".equals(lang.getCode())) ? "zh_cn" : "en_us";
    *///?} else {
    private static Map<String, String> keel$translations(Map<String, String> translations, ResourceManager resources,
                                                         List<String> languages, boolean rtl) {
        String locale = languages.contains("zh_cn") ? "zh_cn" : "en_us";
    //?}
        try (InputStream input = ClientLanguage.class.getResourceAsStream("/assets/keel/lang/" + locale + ".json")) {
            if (input != null) Language.loadFromJson(input, translations::put);
        } catch (IOException e) {
            KeelLog.warn("Could not read Keel translations: " + e);
        }
        return translations;
    }
}
