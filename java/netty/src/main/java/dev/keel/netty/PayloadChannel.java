package dev.keel.netty;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/** Read a bounded resource location without changing packet indices or decoding its body. */
public final class PayloadChannel {
    private PayloadChannel() {}

    public static String name(ByteBuf packet, int index, int size) {
        int end = index + size;
        int start = index;
        while (index < end && packet.getByte(index) < 0 && index - start < 4) index++;
        if (index + 2 >= end || packet.getByte(index++) < 0) return null;
        int length = packet.getUnsignedByte(index++);
        if (length < 3 || length > 127 || length > end - index) return null;
        boolean colon = false;
        for (int i = 0; i < length; i++) {
            int c = packet.getUnsignedByte(index + i);
            if (c == ':' && !colon && i != 0 && i != length - 1) colon = true;
            else if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '.' || c == '-'
                    || colon && c == '/')) return null;
        }
        return colon ? packet.toString(index, length, StandardCharsets.US_ASCII) : null;
    }
}
