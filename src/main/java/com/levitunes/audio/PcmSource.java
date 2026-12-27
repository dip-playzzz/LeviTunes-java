package com.levitunes.audio;

import java.io.IOException;

/** Common streaming interface for decoded audio sources. */
interface PcmSource extends AutoCloseable {
    int sampleRate();
    int channels();
    long durationMs();
    int read(byte[] buffer, int offset, int length) throws IOException;

    /** Optional seek support; implementations may leave the stream unchanged. */
    default void seekTo(long milliseconds) throws IOException { }

    @Override
    void close() throws IOException;
}
