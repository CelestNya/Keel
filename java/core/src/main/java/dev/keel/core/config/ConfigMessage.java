package dev.keel.core.config;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Immutable editor snapshot, edit or result. Wire ordinals are append-only in config_v1. */
public final class ConfigMessage {
    public enum Action { OPEN, EDIT, SAVED, DENIED, INVALID, STALE, FAILED }
    public final Action action;
    public final long revision;
    public final Map<ConfigOption, String> values;
    public final Map<ConfigOption, String> running;

    public ConfigMessage(Action action, long revision, Map<ConfigOption, String> values, Map<ConfigOption, String> running) {
        this.action = action;
        this.revision = revision;
        this.values = copy(values);
        this.running = copy(running);
    }

    private static Map<ConfigOption, String> copy(Map<ConfigOption, String> values) {
        if (values.isEmpty()) return Collections.emptyMap();
        EnumMap<ConfigOption, String> copy = new EnumMap<>(ConfigOption.class);
        copy.putAll(values);
        return Collections.unmodifiableMap(copy);
    }

    public static ConfigMessage empty(Action action) {
        return new ConfigMessage(action, -1, Collections.emptyMap(), Collections.emptyMap());
    }
}
