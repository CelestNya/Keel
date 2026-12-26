package dev.keel.core.nativeio;

import java.nio.ByteBuffer;

/** One event-loop-confined workspace for a single packed palette or light layer. */
public final class NativeGrid {
    private static final int HALF = 4096;
    private final ByteBuffer scratch = ByteBuffer.allocateDirect(2 * HALF);

    /** Fill this view before calling transform. Do not retain it across calls. */
    public ByteBuffer input(int length) {
        if (length < 0 || length > HALF) throw new IllegalArgumentException("Invalid grid length");
        scratch.clear();
        scratch.limit(length);
        return scratch;
    }

    /** Zero output means a literal on encode, or a corrupt grid on decode. */
    public ByteBuffer transform(int bits, boolean light, boolean decode) {
        try {
            int size = NativeBridge.gridTransform(scratch, scratch.position(), bits, light, decode);
            scratch.clear();
            scratch.position(HALF);
            scratch.limit(HALF + size);
            return scratch;
        } catch (NativeException e) {
            throw new IllegalStateException("Native grid transform failed", e);
        }
    }
}
