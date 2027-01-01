package dev.keel.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

/** The replay cursor counts bytes after Minecraft encryption and before replacement TLS. */
final class TcpGameHistory {
    static final int LIMIT = 2 << 20;
    private static final int PAGE = 16384;
    private final byte[][] pages = new byte[LIMIT / PAGE][];
    private final long start;
    private long end;

    TcpGameHistory(long start) { this.start = end = start; }

    void append(ByteBuf bytes) {
        int size = bytes.readableBytes();
        int skip = Math.max(0, size - LIMIT);
        end += skip;
        for (int i = skip; i < size;) {
            int position = (int) end & (LIMIT - 1);
            int page = position / PAGE;
            if (pages[page] == null) pages[page] = new byte[PAGE];
            int count = Math.min(size - i, PAGE - position % PAGE);
            bytes.getBytes(bytes.readerIndex() + i, pages[page], position % PAGE, count);
            i += count;
            end += count;
        }
    }

    boolean contains(long offset) {
        return offset >= start && offset <= end && end - offset <= LIMIT;
    }

    ByteBuf replay(ByteBufAllocator alloc, long offset) {
        if (!contains(offset)) throw new IllegalArgumentException("TCP recovery window exceeded");
        ByteBuf result = alloc.ioBuffer((int) (end - offset));
        while (offset < end) {
            int position = (int) offset & (LIMIT - 1);
            int count = (int) Math.min(end - offset, PAGE - position % PAGE);
            result.writeBytes(pages[position / PAGE], position % PAGE, count);
            offset += count;
        }
        return result;
    }
}
