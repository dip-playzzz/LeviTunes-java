package com.levitunes.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;

import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;

/**
 * Plays through the OpenAL that Minecraft itself uses, so it works wherever the
 * game's sound works (including launchers that have no Java Sound output).
 */
final class AlLine implements PcmLine {
    private static final int BUFFERS = 8;
    private static final int CHUNK_FRAMES = AudioEngine.OUT_RATE / 10;            // 100 ms
    private static final int CHUNK_BYTES = CHUNK_FRAMES * AudioEngine.OUT_FRAME_BYTES;

    private final Object lock = new Object();
    private final int source;
    private final int[] buffers = new int[BUFFERS];
    private final ArrayDeque<Integer> free = new ArrayDeque<>();
    private final HashMap<Integer, Integer> bufferFrames = new HashMap<>();
    private final byte[] pend = new byte[CHUNK_BYTES];
    private int pendLen;
    private final ShortBuffer direct =
            ByteBuffer.allocateDirect(CHUNK_BYTES).order(ByteOrder.nativeOrder()).asShortBuffer();
    private long processedFrames;
    private long lastPosition;
    private volatile boolean closed;
    private volatile boolean paused;
    private float gain = 0.8f;

    AlLine() {
        if (ALC10.alcGetCurrentContext() == 0L)
            throw new IllegalStateException("the game has no active OpenAL context");
        AL10.alGetError();   // clear
        source = AL10.alGenSources();
        if (AL10.alGetError() != AL10.AL_NO_ERROR) throw new IllegalStateException("alGenSources failed");
        AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
        AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, 0f);
        AL10.alSourcef(source, AL10.AL_GAIN, gain);
        for (int i = 0; i < BUFFERS; i++) {
            buffers[i] = AL10.alGenBuffers();
            free.add(buffers[i]);
        }
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            close();
            throw new IllegalStateException("alGenBuffers failed");
        }
    }

    @Override public String name() { return "OpenAL"; }

    @Override public void setGain(int percent) {
        gain = Math.max(0f, Math.min(1f, percent / 100f));
        synchronized (lock) {
            if (!closed) AL10.alSourcef(source, AL10.AL_GAIN, gain);
        }
    }

    @Override public void start() {
        paused = false;
        synchronized (lock) {
            if (closed) return;
            if (AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED) > 0) AL10.alSourcePlay(source);
        }
    }

    @Override public void stop() {
        paused = true;
        synchronized (lock) {
            if (!closed) AL10.alSourcePause(source);
        }
    }

    @Override public void write(byte[] data, int off, int len) {
        while (len > 0 && !closed) {
            int n = Math.min(len, CHUNK_BYTES - pendLen);
            System.arraycopy(data, off, pend, pendLen, n);
            pendLen += n;
            off += n;
            len -= n;
            if (pendLen == CHUNK_BYTES) submit();
        }
    }

    private void reclaim() {
        int done = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
        for (int i = 0; i < done; i++) {
            int b = AL10.alSourceUnqueueBuffers(source);
            Integer frames = bufferFrames.remove(b);
            if (frames != null) processedFrames += frames;
            free.add(b);
        }
    }

    /** Queues the pending bytes; waits for a free buffer. */
    private void submit() {
        int bytes = pendLen / AudioEngine.OUT_FRAME_BYTES * AudioEngine.OUT_FRAME_BYTES;
        if (bytes <= 0) { pendLen = 0; return; }
        while (!closed) {
            synchronized (lock) {
                if (closed) return;
                reclaim();
                if (!free.isEmpty()) {
                    int buf = free.poll();
                    direct.clear();
                    for (int i = 0; i < bytes; i += 2)
                        direct.put((short) ((pend[i] & 0xFF) | (pend[i + 1] << 8)));
                    direct.flip();
                    AL10.alBufferData(buf, AL10.AL_FORMAT_STEREO16, direct, AudioEngine.OUT_RATE);
                    AL10.alSourceQueueBuffers(source, buf);
                    bufferFrames.put(buf, bytes / AudioEngine.OUT_FRAME_BYTES);
                    pendLen = 0;
                    if (!paused && AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING)
                        AL10.alSourcePlay(source);
                    return;
                }
            }
            try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    @Override public void flush() {
        synchronized (lock) {
            if (closed) return;
            AL10.alSourceStop(source);
            reclaim();
            pendLen = 0;
        }
    }

    @Override public void drain() {
        if (pendLen > 0) submit();
        while (!closed) {
            synchronized (lock) {
                if (closed) return;
                reclaim();
                if (free.size() == BUFFERS) return;
                int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                if (state == AL10.AL_STOPPED) return;
            }
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    @Override public long framePosition() {
        synchronized (lock) {
            if (closed) return lastPosition;
            reclaim();
            int off = AL10.alGetSourcei(source, AL11.AL_SAMPLE_OFFSET);
            lastPosition = processedFrames + Math.max(0, off);
            return lastPosition;
        }
    }

    @Override public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            try {
                AL10.alSourceStop(source);
                int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
                for (int i = 0; i < queued; i++) AL10.alSourceUnqueueBuffers(source);
                for (int b : buffers) if (b != 0) AL10.alDeleteBuffers(b);
                AL10.alDeleteSources(source);
            } catch (Throwable ignored) { }
        }
    }
}
