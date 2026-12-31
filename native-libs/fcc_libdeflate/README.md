# fcc_libdeflate native library

`fcc_libdeflate.c` is the JNI bridge used by AschersLink's bundled FastChunkCodec libdeflate deflater
(`dev.ascherslink.legacy.fcc.LibDeflateDeflater` -> `com.aschers.fastchunkcodec.LibDeflateBridge`).

- Prebuilt x86_64 Windows binary packaged into the mod jar:
  `platform/legacy/src/main/resources/natives/fcc_libdeflate.dll`
- Prebuilt binary size: `160,059` bytes
- Prebuilt binary SHA-256: `56101665881c6f38045a17537e4ed484ecde22784c9721cc9b4206e60dfc17cf`
- C source SHA-256: `a2d8402538267fbca166d5f6f12d2cfd0ab13d86e890fda09c61f9ca63dfab6a`
- Linkage: `libdeflate` (zlib wrapper API: `libdeflate_alloc_compressor`,
  `libdeflate_zlib_compress`, `libdeflate_zlib_compress_bound`, `libdeflate_free_compressor`) statically linked.
  PE imports only `KERNEL32.dll` and Windows UCRT `api-ms-win-crt-*` DLLs (no external `libdeflate.dll` needed).
- At runtime the Java side extracts `/natives/fcc_libdeflate.dll` from the mod jar to
  `<gameDir>/.ascherslink/natives/fcc_libdeflate.dll` and loads it with `System.load`, falling back to
  Java `Deflater` when native load fails.

Reference rebuild on Windows x86_64 (MinGW-w64 / UCRT gcc) against libdeflate 1.23 static library:

```bash
gcc -O2 -shared -fPIC \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/win32" -I<path-to-libdeflate-include> \
  fcc_libdeflate.c <path-to-libdeflate.a> \
  -o fcc_libdeflate.dll -Wl,--subsystem,windows
```
