package dev.ascherslink.legacy.util;

import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;

/** Hierarchy-safe cached field lookup (subclass instances inherit private/protected MC fields). */
public final class Reflects {
    private static final ConcurrentHashMap<String, Field> CACHE = new ConcurrentHashMap<>();

    private Reflects() {}

    public static Field field(Object instance, String name) throws NoSuchFieldException {
        return fieldIn(instance.getClass(), name);
    }

    public static Field fieldIn(Class<?> start, String name) throws NoSuchFieldException {
        String key = start.getName() + "#" + name;
        Field cached = CACHE.get(key);
        if (cached != null) return cached;
        Class<?> cur = start;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + start.getName());
    }
}
