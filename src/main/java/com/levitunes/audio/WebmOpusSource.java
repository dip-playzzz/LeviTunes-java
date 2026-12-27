package com.levitunes.audio;

import java.io.IOException;
import java.io.InputStream;

import org.concentus.OpusDecoder;
import org.concentus.OpusException;

/**
 * WebM/Opus audio (YouTube's usual audio format) as 48 kHz PCM. Works on a file or on a
 * live stream, so a song starts playing before it has been downloaded.
 */
public final class WebmOpusSource implements PcmSource {
    private static final int MAX_FRAME = 5760;   // 120 ms at 48 kHz

    private final InputStream raw;
    private final WebmOpusReader reader;
    private final OpusDecoder decoder;
    private final int channels;
    private final long durationMs;
    private final short[] pcm;
    private byte[] out = new byte[0];
    private int outPos, outLen;
    private byte[] pending;
    private int skipSamples;
    private boolean eof;

    public WebmOpusSource(InputStream in) throws IOException {
        this.raw = in;
        this.reader = new WebmOpusReader(in);
        try {
            pending = reader.next();
            if (pending == null) throw new IOException("the file has no Opus audio");
            channels = reader.channels;
            if (channels < 1 || channels > 2) throw new IOException("unsupported channel count " + channels);
            decoder = new OpusDecoder(48000, channels);
        } catch (OpusException e) {
            closeQuietly();
            throw new IOException("Opus decoder: " + e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            closeQuietly();
            throw e;
        }
        durationMs = reader.durationMs();
        skipSamples = reader.preSkip;
        pcm = new short[MAX_FRAME * channels];
    }

    private void closeQuietly() {
        try { raw.close(); } catch (IOException ignored) { }
    }

    @Override public int sampleRate() { return 48000; }
    @Override public int channels() { return channels; }
    @Override public long durationMs() { return durationMs; }

    @Override public int read(byte[] buf, int off, int len) throws IOException {
        int frameBytes = channels * 2;
        while (outPos >= outLen) {
            if (eof) return -1;
            decodeNext();
        }
        int n = Math.min(len, outLen - outPos);
        n -= n % frameBytes;
        if (n <= 0) return 0;
        System.arraycopy(out, outPos, buf, off, n);
        outPos += n;
        return n;
    }

    private void decodeNext() throws IOException {
        byte[] pkt = pending;
        pending = null;
        if (pkt == null) pkt = reader.next();
        if (pkt == null) { eof = true; outPos = outLen = 0; return; }
        int n;
        try {
            n = decoder.decode(pkt, 0, pkt.length, pcm, 0, MAX_FRAME, false);   // samples per channel
        } catch (OpusException e) {
            outPos = outLen = 0;     // a damaged packet: skip it
            return;
        }
        int from = 0;
        if (skipSamples > 0) {
            from = Math.min(skipSamples, n);
            skipSamples -= from;
        }
        int samples = (n - from) * channels;
        if (out.length < samples * 2) out = new byte[samples * 2];
        int p = 0;
        for (int i = from * channels; i < n * channels; i++) {
            short v = pcm[i];
            out[p++] = (byte) v;
            out[p++] = (byte) (v >> 8);
        }
        outPos = 0;
        outLen = p;
    }

    /** Skips packets without decoding them (the file is read in order, so this is a fast scan). */
    @Override public void seekTo(long ms) throws IOException {
        if (ms <= 0) return;
        long target = ms * 48L;            // samples per channel
        long done = 0;
        pending = null;
        outPos = outLen = 0;
        skipSamples = 0;
        while (done < target) {
            byte[] pkt = reader.next();
            if (pkt == null) { eof = true; return; }
            done += packetSamples(pkt);
            // keep the last packet so playback starts on a real one
            if (done >= target) { pending = pkt; }
        }
    }

    /** Samples per channel in an Opus packet (RFC 6716 section 3.1). */
    static int packetSamples(byte[] p) {
        if (p.length == 0) return 0;
        int toc = p[0] & 0xFF;
        int config = toc >> 3;
        int frameSamples;                  // at 48 kHz
        if (config < 12) frameSamples = new int[] {480, 960, 1920, 2880}[config & 3];
        else if (config < 16) frameSamples = (config & 1) == 0 ? 480 : 960;
        else frameSamples = new int[] {120, 240, 480, 960}[config & 3];
        int code = toc & 3;
        int frames;
        if (code == 0) frames = 1;
        else if (code == 3) frames = p.length > 1 ? (p[1] & 0x3F) : 1;
        else frames = 2;
        return frameSamples * Math.max(1, frames);
    }

    @Override public void close() throws IOException { raw.close(); }
}
