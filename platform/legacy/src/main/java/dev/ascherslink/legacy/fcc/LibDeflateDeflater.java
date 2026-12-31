package dev.ascherslink.legacy.fcc;

import com.aschers.fastchunkcodec.LibDeflateBridge;
import dev.ascherslink.legacy.config.AsConfig;

import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Drop-in Deflater subclass produced by ASM in S21/S26 in place of {@code new Deflater(level)}.
 * Delegates zlib compression to libdeflate with a per-thread compressor, falling back to JDK Deflater.
 */
public final class LibDeflateDeflater extends Deflater {
    private static final long[] SELF_TEST = new long[2];

    private static final ThreadLocal<long[]> COMPRESSOR = new ThreadLocal<long[]>() {
        @Override protected long[] initialValue() { return new long[1]; }
    };
    private static final ThreadLocal<byte[]> BUFFER = new ThreadLocal<byte[]>() {
        @Override protected byte[] initialValue() { return new byte[65536]; }
    };

    public static volatile long calls;
    public static volatile long libdeflateCalls;
    public static volatile long fallbacks;
    public static volatile long inputBytes;
    public static volatile long outputBytes;

    private byte[] source;
    private int sourceOffset;
    private int sourceLength;
    private byte[] compressed;
    private int compressedPos;
    private boolean finishCalled;
    private boolean fallback;
    private boolean ended;

    public LibDeflateDeflater(int level) {
        super(6);
    }

    @Override public void setInput(byte[] input, int off, int len) {
        checkBounds(input.length, off, len);
        if (ended) throw new IllegalStateException("Deflater has been closed");
        source = input;
        sourceOffset = off;
        sourceLength = len;
        compressed = null;
        compressedPos = 0;
        finishCalled = false;
        fallback = false;
    }

    @Override public void setInput(byte[] input) {
        setInput(input, 0, input.length);
    }

    @Override public void finish() {
        finishCalled = true;
    }

    private void prepare() {
        if (compressed != null || fallback || source == null) return;
        int level = AsConfig.fccLevel();
        long pointer = 0;
        if (LibDeflateBridge.isAvailable()) {
            long[] holder = COMPRESSOR.get();
            if (holder[0] == 0) holder[0] = LibDeflateBridge.allocCompressor(level);
            pointer = holder[0];
        }
        if (pointer != 0) {
            try {
                int bound = LibDeflateBridge.zlibCompressBound(pointer, sourceLength);
                byte[] out = BUFFER.get();
                if (out.length < bound) {
                    out = new byte[Math.max(bound, out.length * 2)];
                    BUFFER.set(out);
                }
                int n = LibDeflateBridge.zlibCompress(pointer, source, sourceOffset, sourceLength, out, 0, out.length);
                if (n > 0 && n <= out.length) {
                    compressed = Arrays.copyOf(out, n);
                    compressedPos = 0;
                    libdeflateCalls++;
                    inputBytes += sourceLength;
                    outputBytes += n;
                    return;
                }
            } catch (Throwable ignored) {
                // Fall through to JDK Deflater for this packet.
            }
        }
        fallback = true;
        fallbacks++;
        super.setInput(source, sourceOffset, sourceLength);
        super.finish();
    }

    @Override public int deflate(byte[] output, int offset, int length) {
        if (output == null) throw new NullPointerException("output");
        checkBounds(output.length, offset, length);
        if (ended) return 0;
        calls++;
        if (fallback) return super.deflate(output, offset, length);
        prepare();
        if (fallback) return super.deflate(output, offset, length);
        if (compressed == null) return 0;
        int remaining = compressed.length - compressedPos;
        int count = Math.min(remaining, length);
        if (count > 0) {
            System.arraycopy(compressed, compressedPos, output, offset, count);
            compressedPos += count;
        }
        return count;
    }

    @Override public int deflate(byte[] output) {
        return deflate(output, 0, output.length);
    }

    @Override public boolean finished() {
        if (fallback) return super.finished();
        return finishCalled && (compressed == null || compressedPos >= compressed.length);
    }

    @Override public void reset() {
        source = null;
        compressed = null;
        compressedPos = 0;
        finishCalled = false;
        fallback = false;
        super.reset();
    }

    @Override public void end() {
        if (ended) return;
        ended = true;
        super.end();
    }

    private static void checkBounds(int capacity, int offset, int length) {
        if (offset < 0 || length < 0 || offset + length > capacity) {
            throw new IndexOutOfBoundsException();
        }
    }

    /** Startup round-trip check of the JNI bridge against vanilla Inflater. */
    public static synchronized boolean selfTest() {
        if (SELF_TEST[0] != 0) return SELF_TEST[1] != 0;
        boolean ok = false;
        if (LibDeflateBridge.isAvailable()) {
            long ptr = LibDeflateBridge.allocCompressor(6);
            if (ptr != 0) {
                try {
                    byte[] raw = new byte[98304];
                    for (int i = 0; i < raw.length; i++) raw[i] = (byte) ((i * 131) ^ (i >>> 5));
                    int bound = LibDeflateBridge.zlibCompressBound(ptr, raw.length);
                    byte[] out = new byte[bound];
                    int n = LibDeflateBridge.zlibCompress(ptr, raw, 0, raw.length, out, 0, bound);
                    if (n > 0 && n <= bound) {
                        byte[] back = new byte[raw.length];
                        Inflater inflater = new Inflater();
                        try {
                            inflater.setInput(out, 0, n);
                            int written = 0;
                            while (written < back.length) {
                                int r = inflater.inflate(back, written, back.length - written);
                                if (r == 0) break;
                                written += r;
                            }
                            ok = written == raw.length && inflater.finished() && Arrays.equals(raw, back);
                        } catch (DataFormatException failure) {
                            ok = false;
                        } finally {
                            inflater.end();
                        }
                    }
                } catch (Throwable failure) {
                    ok = false;
                } finally {
                    LibDeflateBridge.freeCompressor(ptr);
                }
            }
        }
        SELF_TEST[0] = 1;
        SELF_TEST[1] = ok ? 1 : 0;
        return ok;
    }
}
