package dev.keel.core.nativeio;

import dev.keel.core.log.KeelLog;
import org.tukaani.xz.SingleXZInputStream;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Properties;

/**
 * Extracts and loads the bundled native library.
 *
 * <p>The library is copied to a content-addressed file name so that several game
 * instances (or versions of the mod) never overwrite a library another JVM has mapped.
 * Loading failures are not fatal: callers check {@link #isAvailable()} and fall back to
 * vanilla TCP.
 */
public final class NativeLibrary {
    private static final Object LOCK = new Object();
    private static final String PLATFORM = detectPlatform();
    private static volatile Throwable failure;
    private static volatile boolean loaded;

    /** Fresh in-memory TLS identity for a single TCP login. DER certificate followed by PKCS#8. */
    public static byte[] tcpIdentity() throws NativeException {
        return NativeBridge.tcpIdentity();
    }

    private NativeLibrary() {
    }

    /**
     * Loads the library (once) and starts its I/O runtime.
     *
     * @param cacheDir directory for the extracted library, e.g. {@code .minecraft/.keel}
     * @return {@code true} if native code is usable
     */
    public static boolean load(Path cacheDir) {
        synchronized (LOCK) {
            if (loaded || failure != null) {
                return loaded;
            }
            try {
                // Android launchers commonly put the game directory on noexec shared storage.
                Path library = extract(PLATFORM.startsWith("android-") ? defaultCacheDir() : cacheDir, PLATFORM);
                System.load(library.toAbsolutePath().toString());
                NativeBridge.initialize(KeelLog.threshold().code(), 2);
                loaded = true;
                KeelLog.info("Loaded native transport " + NativeBridge.nativeVersion() + " for " + classifier());
            } catch (Throwable t) {
                failure = t;
                KeelLog.error("Native transport unavailable, falling back to vanilla networking", t);
            }
            return loaded;
        }
    }

    public static boolean isAvailable() {
        return loaded;
    }

    /** Why loading failed, or {@code null}. */
    public static Throwable failure() {
        return failure;
    }

    /** Resource classifier of the running platform, e.g. {@code linux-x86_64}. */
    public static String classifier() {
        return PLATFORM;
    }

    private static String detectPlatform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String abi = os.equals("linux") ? linuxAbi() : "";
        return classifier(os, System.getProperty("os.arch", ""), abi);
    }

    static String classifier(String os, String arch, String abi) {
        String cpu;
        switch (arch.toLowerCase(Locale.ROOT)) {
            case "amd64": case "x86_64": case "x64": cpu = "x86_64"; break;
            case "aarch64": case "arm64": case "arm64-v8a": cpu = "aarch64"; break;
            case "riscv64": case "riscv64gc": cpu = "riscv64"; break;
            case "loongarch64": case "loong64": cpu = "loongarch64"; break;
            default: cpu = "unsupported";
        }
        os = os.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) return "windows-" + cpu;
        if (os.startsWith("mac") || os.equals("darwin")) return "macos-" + cpu;
        if (os.equals("freebsd")) return "freebsd-" + cpu;
        if (os.equals("android") || (os.equals("linux") && abi.equals("bionic"))) return "android-" + cpu;
        if (os.equals("linux")) return "linux-" + cpu + (abi.equals("musl") ? "-musl" : "");
        return "unsupported-" + cpu;
    }

    private static String linuxAbi() {
        String override = System.getProperty("keel.libc", "").toLowerCase(Locale.ROOT);
        if (override.equals("gnu") || override.equals("musl") || override.equals("bionic")) return override;
        if (System.getProperty("java.runtime.name", "").contains("Android")
                || "Dalvik".equals(System.getProperty("java.vm.name"))) return "bionic";
        // Look at the running JVM, not just installed libraries: Alpine can run a glibc JVM.
        try (BufferedReader maps = Files.newBufferedReader(Paths.get("/proc/self/maps"), StandardCharsets.ISO_8859_1)) {
            String abi = mappedAbi(maps);
            if (abi != null) return abi;
        } catch (IOException | SecurityException ignored) {
            // Sandboxed launchers may restrict procfs.
        }
        try {
            if (Files.exists(Paths.get("/etc/alpine-release"))) return "musl";
        } catch (SecurityException ignored) {
            // Default to the standard Linux build when neither probe is available.
        }
        return "gnu";
    }

    static String mappedAbi(BufferedReader maps) throws IOException {
        String line;
        while ((line = maps.readLine()) != null) {
            if (line.contains("/ld-musl-") || line.contains("/libc.musl-")) return "musl";
            if (line.endsWith("/libc.so.6") || line.contains("/ld-linux-")) return "gnu";
            if ((line.contains("/apex/") || line.contains("/system/"))
                    && (line.endsWith("/libc.so") || line.endsWith("/linker64") || line.endsWith("/linker"))) {
                return "bionic";
            }
        }
        return null;
    }

    private static String fileName(String classifier) {
        if (classifier.startsWith("windows-")) {
            return "keel_jni.dll";
        }
        return classifier.startsWith("macos") ? "libkeel_jni.dylib" : "libkeel_jni.so";
    }

    static Path extract(Path cacheDir, String platform) throws IOException, NoSuchAlgorithmException {
        Properties index = new Properties();
        try (InputStream in = resource("index.properties")) {
            index.load(in);
        }
        String entry = index.getProperty(platform);
        if (entry == null) throw new IOException("No native library bundled for " + platform);
        String[] fields = entry.split(" ");
        if (fields.length != 3 || !fields[2].matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid native index entry for " + platform);
        }
        int offset = Integer.parseInt(fields[0]);
        int size = Integer.parseInt(fields[1]);
        String hash = fields[2];
        Path target = cacheDir.resolve(hash.substring(0, 16)).resolve(fileName(platform));
        if (matches(target, size, hash)) return target;

        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "keel", ".tmp");
        try {
            // Each CPU shares one dictionary. Discard the prefix without writing other ABIs to disk.
            String cpu = platform.split("-")[1];
            try (InputStream raw = resource(cpu + ".xz");
                 DataInputStream in = new DataInputStream(new SingleXZInputStream(raw, 10 * 1024));
                 OutputStream out = Files.newOutputStream(temp)) {
                if (in.skipBytes(offset) != offset) throw new EOFException("Truncated native archive");
                byte[] buffer = new byte[64 * 1024];
                for (int left = size; left > 0; ) {
                    int n = Math.min(buffer.length, left);
                    in.readFully(buffer, 0, n);
                    out.write(buffer, 0, n);
                    left -= n;
                }
            }
            if (!matches(temp, size, hash)) throw new IOException("Native checksum mismatch for " + platform);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // Another game instance may already have mapped the same DLL on Windows.
                if (!matches(target, size, hash)) throw e;
            }
            return target;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Default extraction directory when the platform does not provide one. */
    public static Path defaultCacheDir() {
        return Paths.get(System.getProperty("java.io.tmpdir"), "keel-natives");
    }

    private static InputStream resource(String name) throws IOException {
        InputStream in = NativeLibrary.class.getResourceAsStream("/natives/keel/" + name);
        if (in == null) throw new IOException("Missing native resource: " + name);
        return in;
    }

    private static boolean matches(Path file, int size, String hash) throws IOException, NoSuchAlgorithmException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != size) return false;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return hash.equals(hex(digest.digest()));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
