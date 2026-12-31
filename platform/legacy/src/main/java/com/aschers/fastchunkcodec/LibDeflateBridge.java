package com.aschers.fastchunkcodec;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** JNI bridge to the bundled libdeflate compressor. Class name matches the prebuilt DLL symbols. */
public final class LibDeflateBridge {
    private static Path nativeDir = new File(System.getProperty("java.io.tmpdir"), "ascherslink-natives").toPath();
    private static boolean attempted = false;
    private static boolean loaded = false;
    private static String loadError = "not-loaded";

    private LibDeflateBridge() {}

    public static synchronized void configureDirectory(Path directory) {
        if (directory != null && !attempted) nativeDir = directory;
    }

    private static synchronized void ensureLoaded() {
        if (attempted) return;
        attempted = true;
        try {
            String explicit = System.getProperty("ascherslink.libdeflate.path", "").trim();
            if (!explicit.isEmpty()) {
                System.load(new File(explicit).getAbsolutePath());
            } else {
                Files.createDirectories(nativeDir);
                Path target = nativeDir.resolve("fcc_libdeflate.dll");
                long resourceSize = resourceSize();
                if (!Files.exists(target) || (resourceSize > 0 && Files.size(target) != resourceSize)) {
                    Path part = target.resolveSibling("fcc_libdeflate.dll.part");
                    try (InputStream in = LibDeflateBridge.class.getResourceAsStream("/natives/fcc_libdeflate.dll")) {
                        if (in == null) throw new IllegalStateException("Missing /natives/fcc_libdeflate.dll in jar");
                        byte[] buffer = new byte[32768];
                        int n;
                        try (FileOutputStream out = new FileOutputStream(part.toFile())) {
                            while ((n = in.read(buffer)) >= 0) {
                                if (n > 0) out.write(buffer, 0, n);
                            }
                        }
                    }
                    try {
                        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (Exception atomicFailure) {
                        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                System.load(target.toAbsolutePath().toString());
            }
            loaded = true;
            loadError = null;
        } catch (Throwable failure) {
            loaded = false;
            loadError = failure.toString();
        }
    }

    private static long resourceSize() {
        try (InputStream in = LibDeflateBridge.class.getResourceAsStream("/natives/fcc_libdeflate.dll")) {
            if (in == null) return -1;
            long size = 0;
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) size += n;
            return size;
        } catch (Exception failure) {
            return -1;
        }
    }

    public static boolean isAvailable() {
        ensureLoaded();
        return loaded;
    }

    public static String getLoadError() {
        ensureLoaded();
        return loadError;
    }

    public static native long allocCompressor(int level);
    public static native void freeCompressor(long ptr);
    public static native int zlibCompressBound(long ptr, int inLen);
    public static native int zlibCompress(long ptr, byte[] in, int off, int inLen, byte[] out, int outOff, int outAvail);
}
