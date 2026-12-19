package dev.nettest.core.nativeio;

import dev.nettest.core.log.NetTestLog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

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
    private static volatile Throwable failure;
    private static volatile boolean loaded;

    private NativeLibrary() {
    }

    /**
     * Loads the library (once) and starts its I/O runtime.
     *
     * @param cacheDir directory for the extracted library, e.g. {@code .minecraft/.nettest}
     * @return {@code true} if native code is usable
     */
    public static boolean load(Path cacheDir) {
        synchronized (LOCK) {
            if (loaded || failure != null) {
                return loaded;
            }
            try {
                Path library = extract(cacheDir);
                System.load(library.toAbsolutePath().toString());
                NativeBridge.initialize(NetTestLog.threshold().code(), 2);
                loaded = true;
                NetTestLog.info("Loaded native transport " + NativeBridge.nativeVersion() + " for " + classifier());
            } catch (Throwable t) {
                failure = t;
                NetTestLog.error("Native transport unavailable, falling back to vanilla networking", t);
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
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String osName = os.contains("win") ? "windows" : os.contains("mac") ? "macos" : "linux";
        String archName = arch.equals("amd64") || arch.equals("x86_64") ? "x86_64"
                : arch.equals("aarch64") || arch.equals("arm64") ? "aarch64" : arch;
        return osName + "-" + archName;
    }

    static String fileName() {
        String classifier = classifier();
        if (classifier.startsWith("windows")) {
            return "nettest_jni.dll";
        }
        return classifier.startsWith("macos") ? "libnettest_jni.dylib" : "libnettest_jni.so";
    }

    private static Path extract(Path cacheDir) throws IOException, NoSuchAlgorithmException {
        String resource = "/natives/" + classifier() + "/" + fileName();
        byte[] bytes;
        try (InputStream in = NativeLibrary.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("No native library bundled for " + classifier() + " (" + resource + ")");
            }
            bytes = readAll(in);
        }
        String hash = hex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 16);
        Path target = cacheDir.resolve(hash).resolve(fileName());
        if (!Files.exists(target)) {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), "nettest", ".tmp");
            Files.write(temp, bytes);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        return target;
    }

    /** Default extraction directory when the platform does not provide one. */
    public static Path defaultCacheDir() {
        return Paths.get(System.getProperty("java.io.tmpdir"), "nettest-natives");
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(4 << 20);
        byte[] buffer = new byte[64 * 1024];
        for (int n; (n = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
