package dev.keel.core.nativeio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class NativeLibraryTest {
    @TempDir Path cache;

    @Test
    void reusesVerifiedLibraryAndRepairsSameSizeCorruption() throws Exception {
        String platform = NativeLibrary.classifier();
        Path library = NativeLibrary.extract(cache, platform);
        byte[] original = Files.readAllBytes(library);
        Files.setLastModifiedTime(library, FileTime.fromMillis(1000000000000L));
        FileTime time = Files.getLastModifiedTime(library);
        assertEquals(library, NativeLibrary.extract(cache, platform));
        assertEquals(time, Files.getLastModifiedTime(library));
        Files.write(library, new byte[original.length]);
        assertArrayEquals(original, Files.readAllBytes(NativeLibrary.extract(cache, platform)));
        assertThrows(IOException.class, () -> NativeLibrary.extract(cache, "unsupported-x86_64"));
    }

    @Test
    void identifiesTheRunningJvmRatherThanTheMachine() throws IOException {
        assertEquals("macos-x86_64", NativeLibrary.classifier("Darwin", "amd64", ""));
        assertEquals("windows-aarch64", NativeLibrary.classifier("Windows 11", "ARM64", ""));
        assertEquals("android-aarch64", NativeLibrary.classifier("Android", "arm64-v8a", ""));
        assertEquals("linux-unsupported", NativeLibrary.classifier("Linux", "i386", "gnu"));
        assertEquals("unsupported-x86_64", NativeLibrary.classifier("OpenBSD", "x86_64", ""));
        assertEquals("linux-unsupported", NativeLibrary.classifier("Linux", "unknown", "gnu"));
        assertEquals("gnu", maps("/lib64/ld-linux-x86-64.so.2"));
        assertEquals("gnu", maps("/usr/lib/libc.so.6"));
        assertEquals("musl", maps("/lib/ld-musl-aarch64.so.1"));
        assertEquals("musl", maps("/lib/libc.musl-x86_64.so.1"));
        assertEquals("bionic", maps("/apex/com.android.runtime/lib64/bionic/libc.so"));
        assertEquals("bionic", maps("/system/bin/linker64"));
        assertNull(maps("/usr/lib/libjvm.so"));
    }

    private static String maps(String path) throws IOException {
        return NativeLibrary.mappedAbi(new BufferedReader(new StringReader("[heap]\n0000 r-xp " + path)));
    }

    @Test
    void releaseContainsExactlyTwelve64BitTargets() throws Exception {
        Properties index = new Properties();
        try (InputStream in = NativeLibrary.class.getResourceAsStream("/natives/keel/index.properties")) {
            assertNotNull(in);
            index.load(in);
        }
        if (!Boolean.getBoolean("keel.test.release")) {
            assertEquals(1, index.size());
            return;
        }
        assertEquals(12, index.size());
        assertNull(NativeLibrary.class.getResource("/natives/keel/x86.xz"));
        check("Mac OS X", "aarch64", "", 0x0100000c);
        check("Mac OS X", "x86_64", "", 0x01000007);
        check("Windows 10", "amd64", "", 0x8664);
        check("Windows 11", "arm64", "", 0xaa64);
        for (String abi : new String[]{"gnu", "musl"}) {
            check("Linux", "amd64", abi, 62);
            check("Linux", "aarch64", abi, 183);
        }
        check("Linux", "riscv64gc", "gnu", 243);
        check("Linux", "loong64", "gnu", 258);
        check("Linux", "arm64", "bionic", 183);
        check("FreeBSD", "amd64", "", 62);
    }

    private void check(String os, String arch, String abi, int machine) throws Exception {
        String platform = NativeLibrary.classifier(os, arch, abi);
        Path library = NativeLibrary.extract(cache, platform);
        String path = library.toString();
        try (DataInputStream in = new DataInputStream(Files.newInputStream(library))) {
            if (os.startsWith("Mac")) {
                assertEquals(0xcffaedfe, in.readInt(), path);
                assertEquals(machine, Integer.reverseBytes(in.readInt()), path);
            } else if (os.startsWith("Windows")) {
                assertEquals(0x4d5a, in.readUnsignedShort(), path);
                assertEquals(58, in.skipBytes(58), path);
                int skip = Integer.reverseBytes(in.readInt()) - 64;
                assertEquals(skip, in.skipBytes(skip), path);
                assertEquals(0x50450000, in.readInt(), path);
                assertEquals(machine, Short.toUnsignedInt(Short.reverseBytes(in.readShort())), path);
            } else {
                assertEquals(0x7f454c46, in.readInt(), path);
                assertEquals(2, in.readUnsignedByte(), path); // ELFCLASS64
                assertEquals(13, in.skipBytes(13), path);
                assertEquals(machine, Short.toUnsignedInt(Short.reverseBytes(in.readShort())), path);
            }
        }
    }
}
