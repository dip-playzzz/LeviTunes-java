package com.levitunes.audio;

/**
 * Where the engine writes 48 kHz stereo 16-bit little-endian PCM. Two
 * implementations: {@link AlLine} (the game's OpenAL) and {@link JavaLine} (Java Sound).
 */
interface PcmLine {
    /** Blocks while the output is full; returns early once closed. */
    void write(byte[] data, int off, int len);

    /** Starts or resumes playback. */
    void start();

    /** Pauses playback (queued audio is kept). */
    void stop();

    /** Throws away audio that has not been played yet. */
    void flush();

    /** Waits until everything written has been played (or the line is closed). */
    void drain();

    void close();

    /** Frames played so far. */
    long framePosition();

    /** 0..100 */
    void setGain(int percent);

    String name();
}
