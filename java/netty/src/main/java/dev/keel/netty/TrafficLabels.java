package dev.keel.netty;

import dev.keel.core.log.KeelLog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Fallback for loaders that do not add mod resources to Minecraft's language manager. */
public final class TrafficLabels {
    private final Map<String, String> messages = new HashMap<>();
    private String loaded;

    public String get(String language, String key, Object... args) {
        String locale = "zh_cn".equalsIgnoreCase(language) ? "zh_cn" : "en_us";
        if (!locale.equals(loaded)) {
            loaded = locale;
            messages.clear();
            try (InputStream stream = open(locale)) {
                if (stream == null) return key;
                BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
                for (String line; (line = reader.readLine()) != null; ) {
                    int split = line.indexOf('=');
                    if (split > 0) messages.put(line.substring(0, split), line.substring(split + 1));
                }
            } catch (IOException error) {
                KeelLog.error("Could not load Keel HUD labels", error);
            }
        }
        String text = messages.getOrDefault(key, key);
        return args.length == 0 ? text : String.format(Locale.ROOT, text, args);
    }

    private static InputStream open(String locale) {
        InputStream stream = TrafficLabels.class.getResourceAsStream("/dev/keel/hud/" + locale + ".lang");
        return stream != null ? stream : TrafficLabels.class.getResourceAsStream("/assets/keel/lang/" + locale + ".lang");
    }
}
