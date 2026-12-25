package com.levitunes.audio;

import java.io.Closeable;
import java.io.IOException;

/**
 * Decoded PCM stream: signed 16-bit little-endian interleaved samples at the
 * source sample rate and channel count. The engine converts to 48 kHz stereo.
 */
public interface PcmSource extends Closeable {
    int sampleRate();

    int channels();

    /** Total length in milliseconds, 0 when unknown. */
    long durationMs();

    /** Reads up to {@code len} bytes (multiple of frame size) into {@code buf}; -1 at end. */
    int read(byte[] buf, int off, int len) throws IOException;

    /** Skips ahead (or back) to the given position; the default decodes and discards. */
    default void seekTo(long ms) throws IOException {
        if (ms <= 0) return;
        long frameBytes = (long) channels() * 2L;
        long skipFrames = ms * sampleRate() / 1000L;
        skipFrames = skipFrames / 1024L * 1024L;   // whole read blocks for speed
        byte[] tmp = new byte[8192 / (int) Math.max(1, frameBytes / 4) * (int) frameBytes + 16];
        long remaining = skipFrames * frameBytes;
        while (remaining > 0) {
            int n = read(tmp, 0, (int) Math.min(tmp.length, remaining));
            if (n <= 0) break;
            remaining -= n;
        }
    }

    @Override
    void close() throws IOException;
}
