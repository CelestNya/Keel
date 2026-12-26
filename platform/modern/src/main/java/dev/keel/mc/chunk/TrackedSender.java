package dev.keel.mc.chunk;

import dev.keel.core.chunk.BatchFeedback;

/** Bind tracking timestamps to the sender before its first ready chunk. */
public interface TrackedSender {
    void keel$track(BatchFeedback feedback);
}
