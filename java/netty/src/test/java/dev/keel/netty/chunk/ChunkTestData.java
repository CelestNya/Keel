package dev.keel.netty.chunk;

import io.netty.buffer.ByteBuf;

final class ChunkTestData {
    private ChunkTestData() {
    }

    static ChunkLayout layout(ByteBuf packet) {
        ChunkLayout layout = new ChunkLayout();
        layout.append(packet.readableBytes(), false);
        return layout;
    }
}
