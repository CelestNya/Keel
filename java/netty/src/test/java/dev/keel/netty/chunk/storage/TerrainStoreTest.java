package dev.keel.netty.chunk.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TerrainStoreTest {
    @TempDir Path directory;

    @Test
    void freshInstanceReadsOnlyItsScopeAndRejectsCorruption() throws Exception {
        byte[] terrain = new byte[4096];
        terrain[22] = 42;
        TerrainRange entry = new TerrainRange(TerrainCell.at(-1, 31), terrain);
        new TerrainStore(directory, "server/player").write(Collections.singletonList(entry));
        TerrainStore fresh = new TerrainStore(directory, "server/player");
        assertArrayEquals(terrain, fresh.read().get(0).data());
        assertTrue(new TerrainStore(directory, "server/other").read().isEmpty());
        assertTrue(new TerrainStore(directory, "other/player").read().isEmpty());
        try (Stream<Path> files = Files.list(directory)) {
            Path file = files.findFirst().get();
            byte[] contents = Files.readAllBytes(file);
            assertEquals(0, fresh.read().get(0).cell().distance(TerrainCell.at(-16, 16)));
            contents[8] ^= 1; // Cell metadata is covered by the file checksum.
            Files.write(file, contents);
            assertThrows(IOException.class, fresh::read);
            contents[8] ^= 1;
            contents[contents.length - 1] ^= 1;
            Files.write(file, contents);
            assertThrows(IOException.class, fresh::read);
            Files.write(file, new byte[0]);
            assertThrows(IOException.class, fresh::read);
        }
        fresh.write(Collections.singletonList(entry));
        assertArrayEquals(terrain, fresh.read().get(0).data());
    }

    @Test
    void boundsScopesAndLeavesUnrelatedFilesAlone() throws Exception {
        Files.createFile(directory.resolve("other.kch"));
        for (int i = 0; i < 12; i++) {
            new TerrainStore(directory, "host" + i).write(Collections.singletonList(
                    new TerrainRange(TerrainCell.at(0, 0), new byte[256])));
        }
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(9, files.count());
        }
        assertTrue(Files.exists(directory.resolve("other.kch")));
        assertEquals(1, new TerrainStore(directory, "host11").read().size());
    }
}
