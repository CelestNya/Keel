package dev.keel.netty.chunk.storage;

import dev.keel.core.log.KeelLog;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Bounded client snapshots. The single worker orders a disconnect before the next login. */
public final class TerrainStore {
    public static final int LIMIT = 4096;
    public static final int MIN_BYTES = 256;
    public static final int MAX_BYTES = 4096;
    public static final int DIGEST_BYTES = 32;
    private static final int MAGIC = 0x4b435201; // KCR, regional snapshot format 1
    private static final int SCOPES = 8;
    private static final ExecutorService IO = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> {
                Thread worker = new Thread(task, "Keel terrain cache");
                worker.setDaemon(true);
                return worker;
            }, new ThreadPoolExecutor.DiscardPolicy());

    private final Path file;

    public TerrainStore(Path directory, String scope) {
        String name = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest(scope.getBytes(StandardCharsets.UTF_8)));
        file = directory.resolve(name + ".kch");
    }

    public static byte[] digest(byte[] data) {
        return sha256().digest(data);
    }

    private static byte[] checksum(byte[] location, byte[] data) {
        MessageDigest hash = sha256();
        hash.update(location);
        return hash.digest(data);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public void load(Consumer<List<TerrainRange>> ready) {
        IO.execute(() -> {
            try {
                ready.accept(read());
            } catch (IOException | SecurityException e) {
                KeelLog.debug("Ignoring unavailable terrain cache: " + e);
            }
        });
    }

    public void save(List<TerrainRange> snapshot) {
        if (!snapshot.isEmpty()) {
            IO.execute(() -> {
                try {
                    write(merge(snapshot));
                } catch (IOException | SecurityException e) {
                    KeelLog.debug("Could not save terrain cache: " + e);
                }
            });
        }
    }

    /** Lists are in ascending priority order. Keep the current visit and fill spare slots from disk. */
    List<TerrainRange> merge(List<TerrainRange> current) {
        if (current.size() >= LIMIT) {
            return current;
        }
        List<TerrainRange> previous;
        try {
            previous = read();
        } catch (IOException corrupt) {
            // A broken snapshot must not prevent a clean replacement.
            return current;
        }
        if (previous.isEmpty()) {
            return current;
        }
        Set<ByteBuffer> seen = new HashSet<>();
        for (TerrainRange entry : current) {
            seen.add(entry.identifier());
        }
        List<TerrainRange> combined = new ArrayList<>(LIMIT);
        for (int i = previous.size() - 1; i >= 0 && combined.size() + current.size() < LIMIT; i--) {
            TerrainRange entry = previous.get(i);
            if (seen.add(entry.identifier())) {
                combined.add(entry);
            }
        }
        Collections.reverse(combined);
        combined.addAll(current);
        return combined;
    }

    List<TerrainRange> read() throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return Collections.emptyList();
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = in.readInt();
            int count = in.readUnsignedShort();
            if (magic != MAGIC || count > LIMIT) {
                throw new IOException("Invalid terrain snapshot");
            }
            List<TerrainRange> entries = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int length = in.readUnsignedShort();
                if (length < MIN_BYTES || length > MAX_BYTES) {
                    throw new IOException("Invalid terrain block length");
                }
                byte[] location = new byte[TerrainCell.BYTES];
                in.readFully(location);
                byte[] expected = new byte[DIGEST_BYTES];
                byte[] data = new byte[length];
                in.readFully(expected);
                in.readFully(data);
                if (!Arrays.equals(expected, checksum(location, data))) {
                    throw new IOException("Corrupt terrain block");
                }
                entries.add(new TerrainRange(TerrainCell.decode(location), data));
            }
            if (in.read() != -1) {
                throw new IOException("Trailing terrain data");
            }
            return entries;
        }
    }

    void write(List<TerrainRange> entries) throws IOException {
        if (entries.size() > LIMIT) {
            throw new IOException("Too many terrain blocks");
        }
        Path directory = Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(directory, "keel-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC);
                out.writeShort(entries.size());
                for (TerrainRange entry : entries) {
                    byte[] data = entry.data();
                    if (data.length < MIN_BYTES || data.length > MAX_BYTES) {
                        throw new IOException("Invalid terrain block length");
                    }
                    out.writeShort(data.length);
                    byte[] location = entry.cell().encode();
                    out.write(location);
                    out.write(checksum(location, data));
                    out.write(data);
                }
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        List<Path> older = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.kch")) {
            for (Path path : files) {
                if (!path.equals(file) && path.getFileName().toString().matches("[\\w-]{43}\\.kch")
                        && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    older.add(path);
                }
            }
        }
        older.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
        for (int i = 0; i <= older.size() - SCOPES; i++) {
            Files.deleteIfExists(older.get(i));
        }
    }
}
