package dev.nettest.core.nativeio;

import java.io.IOException;

/** Thrown by native methods; the message contains the full Rust error chain. */
public final class NativeException extends IOException {
    private static final long serialVersionUID = 1L;

    public NativeException(String message) {
        super(message);
    }
}
