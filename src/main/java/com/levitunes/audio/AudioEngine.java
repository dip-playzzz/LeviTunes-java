package com.levitunes.audio;

import com.levitunes.online.YtService;
import com.levitunes.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Control;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.SourceDataLine;

/**
 * Single-stream playback engine. Decoders produce signed 16-bit PCM at their
 * native rate; this class resamples to 48 kHz stereo and writes to a Java Sound
 * {@link SourceDataLine}. All blocking work runs on one worker thread and is
 * cancelled by bumping a generation counter, mirroring the v1.12.4 engine.
 */
public final class AudioEngine {
    public static final int OUT_RATE = 48000;
    public static final int OUT_CHANNELS = 2;
    public static final int OUT_FRAME_BYTES = OUT_CHANNELS * 2;
    private static final AudioFormat OUT_FORMAT =
            new AudioFormat(OUT_RATE, 16, OUT_CHANNELS, true, false);

    private static final class Descriptor {
        final String key;
        final Path localFile;
        final String videoId;
        final Path cacheDir;
        final long fallbackDurationMs;

        Descriptor(String key, Path localFile, String videoId, Path cacheDir, long fallbackDurationMs) {
            this.key = key;
            this.localFile = localFile;
            this.videoId = videoId;
            this.cacheDir = cacheDir;
            this.fallbackDurationMs = fallbackDurationMs;
        }
    }

    public static final class Snapshot {
        public final boolean hasMedia;
        public final boolean playing;
        public final boolean paused;
        public final boolean loading;
        public final boolean completed;
        public final String path;
        public final long positionMs;
        public final long durationMs;
        public final int completionSerial;
        public final int volumePercent;
        public final String error;

        Snapshot(boolean hasMedia, boolean playing, boolean paused, boolean loading,
                 boolean completed, String path, long positionMs, long durationMs,
                 int completionSerial, int volumePercent, String error) {
            this.hasMedia = hasMedia;
            this.playing = playing;
            this.paused = paused;
            this.loading = loading;
            this.completed = completed;
            this.path = path == null ? "" : path;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.completionSerial = completionSerial;
            this.volumePercent = volumePercent;
            this.error = error == null ? "" : error;
        }
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LeviTunes-audio");
        t.setDaemon(true);
        return t;
    });
    private final Object lineLock = new Object();
    private SourceDataLine line;

    // Guarded by "this".
    private volatile long generation;
    private Descriptor descriptor;
    private boolean hasMedia;
    private boolean playing;
    private boolean paused;
    private boolean loading;
    private boolean completed;
    private String path = "";
    private long baseMs;
    private long durationMs;
    private int completionSerial;
    private int volumePercent = 80;
    private String error = "";

    public AudioEngine() { }

    public void setVolumePercent(int percent) {
        int v = Math.max(0, Math.min(100, percent));
        synchronized (this) { volumePercent = v; }
        synchronized (lineLock) {
            if (line != null) applyGain(line, v);
        }
    }

    public void playLocal(Path file, long startMs) {
        String key = file == null ? "" : file.toAbsolutePath().normalize().toString();
        start(new Descriptor(key, file, null, null, 0L), Math.max(0, startMs));
    }

    public void playRemote(String videoId, Path cacheDir, String key, long fallbackDurationMs, long startMs) {
        start(new Descriptor(key, null, videoId, cacheDir, Math.max(0, fallbackDurationMs)), Math.max(0, startMs));
    }

    private void start(Descriptor desc, long startMs) {
        long myGen;
        synchronized (this) {
            generation++;
            myGen = generation;
            descriptor = desc;
            hasMedia = true;
            loading = true;
            playing = false;
            paused = false;
            completed = false;
            path = desc.key;
            baseMs = startMs;
            durationMs = desc.fallbackDurationMs;
            error = "";
        }
        releaseLine(true);
        worker.execute(() -> run(myGen, desc, startMs));
    }

    public void pause() {
        boolean changed = false;
        synchronized (this) {
            if (hasMedia && playing && !paused) {
                paused = true;
                playing = false;
                changed = true;
            }
        }
        if (changed) {
            synchronized (lineLock) {
                if (line != null) try { line.stop(); } catch (Throwable ignored) { }
            }
        }
    }

    public void resume() {
        boolean changed = false;
        synchronized (this) {
            if (hasMedia && paused && !loading) {
                paused = false;
                playing = true;
                changed = true;
            }
        }
        if (changed) {
            synchronized (lineLock) {
                if (line != null) try { line.start(); } catch (Throwable ignored) { }
            }
        }
    }

    /** Seeks to a new position in the current track by reopening the source. */
    public void seek(long ms) {
        Descriptor d;
        synchronized (this) {
            d = descriptor;
            if (d == null || !hasMedia) return;
        }
        start(d, Math.max(0, ms));
    }

    public void stop() {
        synchronized (this) {
            generation++;
            descriptor = null;
            hasMedia = false;
            playing = false;
            paused = false;
            loading = false;
            completed = false;
            path = "";
            baseMs = 0;
            durationMs = 0;
            error = "";
        }
        releaseLine(true);
    }

    private void releaseLine(boolean flush) {
        SourceDataLine l;
        synchronized (lineLock) {
            l = line;
            line = null;
            if (l != null) {
                try { if (flush) l.flush(); } catch (Throwable ignored) { }
                try { l.stop(); } catch (Throwable ignored) { }
                try { l.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private void wakeLine() {
        synchronized (lineLock) {
            if (line != null) {
                try { line.stop(); } catch (Throwable ignored) { }
                try { line.flush(); } catch (Throwable ignored) { }
            }
        }
    }

    private boolean isCurrent(long myGen) {
        return generation == myGen;
    }

    private void applyGain(SourceDataLine l, int percent) {
        float pct = percent / 100f;
        try {
            Control c = l.getControl(FloatControl.Type.MASTER_GAIN);
            if (c instanceof FloatControl gain) {
                float min = gain.getMinimum(), max = gain.getMaximum();
                float db = percent <= 0 ? min : (float) (20.0 * Math.log10(pct));
                gain.setValue(Math.max(min, Math.min(max, db)));
                return;
            }
        } catch (Throwable ignored) { }
        try {
            Control c = l.getControl(FloatControl.Type.VOLUME);
            if (c instanceof FloatControl vol) {
                vol.setValue(Math.max(vol.getMinimum(), Math.min(vol.getMaximum(), pct)));
            }
        } catch (Throwable ignored) { }
    }

    private SourceDataLine openLine() throws Exception {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, OUT_FORMAT);
        SourceDataLine l = (SourceDataLine) AudioSystem.getLine(info);
        l.open(OUT_FORMAT, OUT_RATE * OUT_FRAME_BYTES / 5);   // ~200 ms buffer
        return l;
    }

    private void fail(long myGen, String message) {
        synchronized (this) {
            if (generation != myGen) return;
            loading = false;
            playing = false;
            paused = false;
            error = message == null ? "Playback failed" : message;
        }
        releaseLine(true);
    }

    private void run(long myGen, Descriptor desc, long startMs) {
        if (!isCurrent(myGen)) return;
        PcmSource src = null;
        SourceDataLine ownedLine = null;
        try {
            Path file = desc.localFile;
            if (file == null && desc.videoId != null) {
                if (desc.cacheDir == null) throw new IOException("No stream cache folder");
                file = YtService.downloadCachedStream(desc.videoId, desc.cacheDir);
            }
            if (file == null) throw new IOException("No audio file");
            if (!isCurrent(myGen)) return;
            src = AudioFiles.open(file);
            if (!isCurrent(myGen)) { closeQuietly(src); return; }

            int srcRate = src.sampleRate();
            int srcChannels = src.channels();
            if (srcRate <= 0 || srcChannels <= 0) throw new IOException("Unsupported audio format");

            long realDuration = src.durationMs();
            long knownDuration;
            synchronized (this) {
                if (generation != myGen) { closeQuietly(src); return; }
                if (realDuration > 0) durationMs = realDuration;
                knownDuration = durationMs;
            }
            if (startMs > 0 && knownDuration > 0 && startMs >= knownDuration) {
                // Seeking at/after the end: complete immediately.
                complete(myGen, knownDuration > 0 ? knownDuration : startMs);
                closeQuietly(src);
                return;
            }
            if (startMs > 0) {
                try { src.seekTo(startMs); } catch (Throwable ignored) { }
                if (!isCurrent(myGen)) { closeQuietly(src); return; }
            }

            SourceDataLine l;
            try {
                l = openLine();
            } catch (Throwable t) {
                fail(myGen, "Audio output unavailable: " + TextUtil.describe(t));
                closeQuietly(src);
                return;
            }
            ownedLine = l;
            synchronized (lineLock) {
                if (!isCurrent(myGen)) {
                    try { l.close(); } catch (Throwable ignored) { }
                    closeQuietly(src);
                    return;
                }
                line = l;
                applyGain(l, volumePercent);
                l.start();
            }
            synchronized (this) {
                if (generation != myGen) {
                    closeQuietly(src);
                    return;
                }
                loading = false;
                playing = true;
                paused = false;
            }

            streamToLine(myGen, src, l, srcRate, srcChannels);
            if (isCurrent(myGen)) {
                // Drain what has been written; flush() from control commands unblocks this.
                try { l.drain(); } catch (Throwable ignored) { }
                if (isCurrent(myGen)) {
                    long playedFrames;
                    synchronized (lineLock) { playedFrames = l.getLongFramePosition(); }
                    letEnd:
                    {
                        long dur;
                        long base;
                        synchronized (this) {
                            if (generation != myGen) break letEnd;
                            dur = durationMs;
                            base = baseMs;
                        }
                        long pos = base + playedFrames * 1000L / OUT_RATE;
                        synchronized (this) {
                            if (generation != myGen) break letEnd;
                            baseMs = dur > 0 ? dur : Math.max(baseMs, pos);
                        }
                        complete(myGen, dur);
                    }
                }
            }
        } catch (Throwable t) {
            if (isCurrent(myGen))
                fail(myGen, "Playback failed: " + TextUtil.describe(t));
        } finally {
            if (ownedLine != null) {
                synchronized (lineLock) {
                    if (line == ownedLine) line = null;
                }
                try { ownedLine.stop(); } catch (Throwable ignored) { }
                try { ownedLine.close(); } catch (Throwable ignored) { }
            }
            closeQuietly(src);
        }
    }

    private void complete(long myGen, long durMs) {
        synchronized (this) {
            if (generation != myGen) return;
            loading = false;
            playing = false;
            paused = false;
            completed = true;
            baseMs = durMs > 0 ? durMs : baseMs;
            completionSerial++;
        }
        releaseLine(false);
    }

    private void streamToLine(long myGen, PcmSource src, SourceDataLine l,
                              int srcRate, int srcChannels) throws IOException {
        int frameBytes = srcChannels * 2;
        int rawFrames = 4096;
        byte[] raw = new byte[rawFrames * frameBytes];
        double step = srcRate / (double) OUT_RATE;
        double t = 1.0;                    // initial position (first frame)
        float prevL = 0f, prevR = 0f;
        boolean firstChunk = true;
        int outCapacityFrames = (int) Math.ceil(rawFrames * step) + 16;
        byte[] out = new byte[outCapacityFrames * OUT_FRAME_BYTES];
        long framesWritten = 0;
        boolean pausedLogged = false;

        while (isCurrent(myGen)) {
            int n = src.read(raw, 0, raw.length);
            if (n < 0) break;
            if (n == 0) continue;
            int frames = n / frameBytes;
            if (frames <= 0) continue;

            float[] left = new float[frames + 1];
            float[] right = new float[frames + 1];
            for (int i = 0; i < frames; i++) {
                int base = i * frameBytes;
                int s0 = (short) ((raw[base] & 0xFF) | (raw[base + 1] << 8));
                float lv = s0;
                float rv;
                if (srcChannels == 1) {
                    rv = lv;
                } else {
                    int s1 = (short) ((raw[base + 2] & 0xFF) | (raw[base + 3] << 8));
                    rv = s1;
                }
                left[i + 1] = lv / 32768f;
                right[i + 1] = rv / 32768f;
            }
            if (firstChunk) {
                left[0] = left[1];
                right[0] = right[1];
                t = 1.0;
                firstChunk = false;
            } else {
                left[0] = prevL;
                right[0] = prevR;
            }
            prevL = left[frames];
            prevR = right[frames];

            int outPos = 0;
            while (t < frames) {
                int i0 = (int) t;
                float f = (float) (t - i0);
                float l0 = left[i0], l1 = left[i0 + 1];
                float r0 = right[i0], r1 = right[i0 + 1];
                float lv = l0 + (l1 - l0) * f;
                float rv = r0 + (r1 - r0) * f;
                int sl = (int) Math.round(lv * 32767f);
                int sr = (int) Math.round(rv * 32767f);
                sl = Math.max(-32768, Math.min(32767, sl));
                sr = Math.max(-32768, Math.min(32767, sr));
                out[outPos++] = (byte) (sl & 0xFF);
                out[outPos++] = (byte) ((sl >> 8) & 0xFF);
                out[outPos++] = (byte) (sr & 0xFF);
                out[outPos++] = (byte) ((sr >> 8) & 0xFF);
                t += step;
            }
            t -= frames;

            if (outPos > 0) {
                writeAll(myGen, l, out, outPos);
                framesWritten += outPos / OUT_FRAME_BYTES;
            }
        }
        // Keep compiler happy about the local used for diagnostics.
        if (framesWritten < 0) pausedLogged = true;
    }

    private void writeAll(long myGen, SourceDataLine l, byte[] data, int len) {
        int off = 0;
        int align = 4;
        int chunk = 2048 * align;
        while (off < len && isCurrent(myGen)) {
            int n = Math.min(chunk, len - off);
            n = n / align * align;
            if (n <= 0) break;
            try {
                l.write(data, off, n);
            } catch (Throwable t) {
                return;
            }
            off += n;
        }
    }

    private static void closeQuietly(PcmSource src) {
        if (src != null) try { src.close(); } catch (Throwable ignored) { }
    }

    public Snapshot snapshot() {
        boolean hm, pl, pa, lo, co;
        String p, err;
        long b, dur;
        int cs, vol;
        synchronized (this) {
            hm = hasMedia; pl = playing; pa = paused; lo = loading; co = completed;
            p = path; err = error; b = baseMs; dur = durationMs;
            cs = completionSerial; vol = volumePercent;
        }
        long pos = b;
        if (hm) {
            synchronized (lineLock) {
                if (line != null) {
                    long frames = line.getLongFramePosition();
                    pos = b + frames * 1000L / OUT_RATE;
                    if (dur > 0 && pos > dur) pos = dur;
                }
            }
        }
        return new Snapshot(hm, pl, pa, lo, co, p, pos, dur, cs, vol, err);
    }

    public void shutdown() {
        stop();
        worker.shutdownNow();
    }
}
