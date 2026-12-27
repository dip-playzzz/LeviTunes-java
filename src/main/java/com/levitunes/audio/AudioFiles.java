package com.levitunes.audio;

import com.levitunes.util.TextUtil;

import org.jcodec.codecs.aac.AACDecoder;
import org.jcodec.codecs.aac.ADTSParser;
import org.jcodec.common.DemuxerTrack;
import org.jcodec.common.DemuxerTrackMeta;
import org.jcodec.common.io.FileChannelWrapper;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.model.AudioBuffer;
import org.jcodec.common.model.Packet;
import org.jcodec.containers.mp4.demuxer.MP4Demuxer;
import org.jflac.sound.spi.FlacAudioFileReader;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.UnsupportedAudioFileException;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

/**
 * Opens local audio files as signed 16-bit little-endian PCM streams.
 * Supported: WAV (PCM / float), MP3 (JLayer), OGG Vorbis (LWJGL STBVorbis),
 * FLAC (jflac) and M4A/AAC (jcodec MP4 demuxer + AAC decoder, plus raw ADTS).
 * Everything else fails with a readable message instead of crashing.
 */
public final class AudioFiles {
    private AudioFiles() { }

    public static boolean isDecodableName(String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp3") || lower.endsWith(".mp2") || lower.endsWith(".mp1")
                || lower.endsWith(".mpa") || lower.endsWith(".wav") || lower.endsWith(".wave")
                || lower.endsWith(".bwf") || lower.endsWith(".ogg") || lower.endsWith(".oga")
                || lower.endsWith(".flac") || lower.endsWith(".m4a") || lower.endsWith(".m4b")
                || lower.endsWith(".m4r") || lower.endsWith(".aac") || lower.endsWith(".adts")
                || lower.endsWith(".mka") || lower.endsWith(".webm");
    }

    public static PcmSource open(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file))
            throw new IOException("File not found: " + (file == null ? "?" : file.getFileName()));
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        byte[] head = readHead(file, 64);
        String kind;
        if (startsWith(head, "RIFF") && indexOf(head, "WAVE", 0, 12) >= 0) kind = "wav";
        else if (startsWith(head, "fLaC")) kind = "flac";
        else if (startsWith(head, "OggS")) kind = "ogg";
        else if (head.length >= 4 && (head[0] & 0xFF) == 0x1A && (head[1] & 0xFF) == 0x45
                && (head[2] & 0xFF) == 0xDF && (head[3] & 0xFF) == 0xA3) kind = "webm";   // EBML (WebM / Matroska)
        else if (head.length >= 8 && startsWith(head, 4, "ftyp")) kind = "m4a";
        else if (isAdts(head) && (lower.endsWith(".aac") || lower.endsWith(".adts"))) kind = "adts";
        else if (isMp3(head, lower)) kind = "mp3";
        else if (lower.endsWith(".m4a") || lower.endsWith(".m4b") || lower.endsWith(".m4r")) kind = "m4a";
        else if (lower.endsWith(".ogg") || lower.endsWith(".oga")) kind = "ogg";
        else if (lower.endsWith(".flac")) kind = "flac";
        else if (lower.endsWith(".wav") || lower.endsWith(".wave") || lower.endsWith(".bwf")) kind = "wav";
        else if (lower.endsWith(".mp3") || lower.endsWith(".mp2") || lower.endsWith(".mp1") || lower.endsWith(".mpa"))
            kind = "mp3";
        else if (lower.endsWith(".webm") || lower.endsWith(".mka") || lower.endsWith(".opus"))
            kind = "webm";
        else
            throw new IOException("Unsupported audio format: " + file.getFileName());

        switch (kind) {
            case "wav": return new WavSource(file);
            case "flac": return new FlacSource(file);
            case "ogg": return new OggSource(file);
            case "m4a": return new Mp4Source(file);
            case "webm": return new WebmOpusSource(Files.newInputStream(file));
            case "adts": return new AdtsSource(file);
            default: return new Mp3Source(file);
        }
    }

    private static byte[] readHead(Path file, int max) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(max);
        }
    }

    private static boolean startsWith(byte[] data, String s) {
        return startsWith(data, 0, s);
    }

    private static boolean startsWith(byte[] data, int off, String s) {
        if (data.length < off + s.length()) return false;
        for (int i = 0; i < s.length(); i++)
            if ((data[off + i] & 0xFF) != s.charAt(i)) return false;
        return true;
    }

    private static int indexOf(byte[] data, String s, int from, int to) {
        int limit = Math.min(to, data.length) - s.length();
        for (int i = from; i <= limit; i++) {
            boolean ok = true;
            for (int j = 0; j < s.length(); j++) {
                if ((data[i + j] & 0xFF) != s.charAt(j)) { ok = false; break; }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static boolean isAdts(byte[] head) {
        return head.length >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xF6) == 0xF0;
    }

    private static boolean isMp3(byte[] head, String lowerName) {
        int i = 0;
        if (startsWith(head, "ID3") && head.length >= 10) {
            int size = ((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                    | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F);
            i = 10 + size;
        }
        while (i + 4 <= head.length) {
            int b0 = head[i] & 0xFF, b1 = head[i + 1] & 0xFF;
            if (b0 == 0xFF && (b1 & 0xE0) == 0xE0) {
                int version = (b1 >> 3) & 3;   // 1 is reserved
                int layer = (b1 >> 1) & 3;     // 0 is reserved
                if (version != 1 && layer != 0) return true;
            }
            i++;
        }
        return lowerName.endsWith(".mp3") || lowerName.endsWith(".mp2")
                || lowerName.endsWith(".mp1") || lowerName.endsWith(".mpa");
    }

    // ---- PCM helpers ------------------------------------------------------

    /** Converts arbitrary PCM to 16-bit signed little-endian. */
    static byte[] to16Le(byte[] in, int inLen, int bits, int channels,
                         boolean signed, boolean bigEndian) {
        int bps = (bits + 7) / 8;
        int frameSize = channels * bps;
        if (frameSize <= 0 || inLen < frameSize) return new byte[0];
        int frames = inLen / frameSize;
        byte[] out = new byte[frames * channels * 2];
        int o = 0;
        for (int f = 0; f < frames; f++) {
            int base = f * frameSize;
            for (int c = 0; c < channels; c++) {
                int off = base + c * bps;
                int value;
                if (bps == 1) {
                    int v = in[off] & 0xFF;
                    value = (v - 128) << 8;
                } else if (bps == 2) {
                    value = bigEndian ? ((in[off] << 8) | (in[off + 1] & 0xFF))
                            : ((in[off + 1] << 8) | (in[off] & 0xFF));
                    if (!signed) value -= 32768;
                } else if (bps == 3) {
                    int b0 = in[off] & 0xFF, b1 = in[off + 1] & 0xFF, b2 = in[off + 2] & 0xFF;
                    int v = bigEndian ? ((b0 << 16) | (b1 << 8) | b2) : ((b2 << 16) | (b1 << 8) | b0);
                    if ((v & 0x800000) != 0) v |= 0xFF000000;
                    value = v >> 8;
                } else {
                    int b0 = in[off] & 0xFF, b1 = in[off + 1] & 0xFF,
                            b2 = in[off + 2] & 0xFF, b3 = in[off + 3] & 0xFF;
                    int v = bigEndian ? ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3)
                            : ((b3 << 24) | (b2 << 16) | (b1 << 8) | b0);
                    value = v >> 16;
                }
                value = Math.max(-32768, Math.min(32767, value));
                out[o++] = (byte) (value & 0xFF);
                out[o++] = (byte) ((value >> 8) & 0xFF);
            }
        }
        return out;
    }

    static byte[] shortsToLe16(short[] samples, int count) {
        byte[] out = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            int v = samples[i];
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    /** Simple growable FIFO of PCM bytes. */
    static final class PcmQueue {
        private byte[] data = new byte[32768];
        private int readPos, writePos;

        int size() { return writePos - readPos; }

        void clear() { readPos = 0; writePos = 0; }

        void write(byte[] src, int off, int len) {
            if (len <= 0) return;
            if (writePos + len > data.length) {
                int remaining = writePos - readPos;
                if (remaining + len > data.length) {
                    int cap = data.length;
                    while (cap < remaining + len) cap *= 2;
                    byte[] bigger = new byte[cap];
                    System.arraycopy(data, readPos, bigger, 0, remaining);
                    data = bigger;
                } else {
                    System.arraycopy(data, readPos, data, 0, remaining);
                }
                readPos = 0;
                writePos = remaining;
            }
            System.arraycopy(src, off, data, writePos, len);
            writePos += len;
        }

        void write(byte[] src) { write(src, 0, src.length); }

        int read(byte[] dst, int off, int len) {
            int available = writePos - readPos;
            if (available <= 0) return 0;
            int n = Math.min(len, available);
            System.arraycopy(data, readPos, dst, off, n);
            readPos += n;
            if (readPos == writePos) { readPos = 0; writePos = 0; }
            return n;
        }
    }

    // ---- WAV --------------------------------------------------------------

    private static final class WavSource implements PcmSource {
        private final FileChannel channel;
        private final int channels;
        private final int sampleRate;
        private final int bits;
        private final boolean floatPcm;
        private final int blockAlign;
        private final long dataStart;
        private final long dataSize;
        private long dataPos;
        private final byte[] raw = new byte[16384];
        private final PcmQueue queue = new PcmQueue();

        WavSource(Path file) throws IOException {
            FileChannel ch = FileChannel.open(file, StandardOpenOption.READ);
            boolean ok = false;
            try {
                int headLen = (int) Math.min(ch.size(), 1 << 20);
                ByteBuffer bb = ByteBuffer.allocate(headLen).order(ByteOrder.LITTLE_ENDIAN);
                while (bb.hasRemaining()) {
                    if (ch.read(bb, bb.position()) <= 0) break;
                }
                byte[] bytes = bb.array();
                if (indexOf(bytes, "RIFF", 0, 4) != 0 || indexOf(bytes, "WAVE", 0, 12) < 0)
                    throw new IOException("Not a WAV file");
                int pos = 12;
                int fmtTag = 1, fc = 0, rate = 0, fbits = 0, align = 0;
                long start = -1, size = 0;
                while (pos + 8 <= bytes.length) {
                    String id = new String(bytes, pos, 4, StandardCharsets.US_ASCII);
                    long chunkSize = (bytes[pos + 4] & 0xFFL) | ((bytes[pos + 5] & 0xFFL) << 8)
                            | ((bytes[pos + 6] & 0xFFL) << 16) | ((bytes[pos + 7] & 0xFFL) << 24);
                    int body = pos + 8;
                    if (id.equals("fmt ") && body + 16 <= bytes.length) {
                        ByteBuffer fb = ByteBuffer.wrap(bytes, body, 16).order(ByteOrder.LITTLE_ENDIAN);
                        fmtTag = fb.getShort() & 0xFFFF;
                        fc = fb.getShort() & 0xFFFF;
                        rate = fb.getInt();
                        fb.getInt();
                        align = fb.getShort() & 0xFFFF;
                        fbits = fb.getShort() & 0xFFFF;
                        if (fmtTag == 0xFFFE && body + 26 <= bytes.length)
                            fmtTag = (bytes[body + 24] & 0xFF) | ((bytes[body + 25] & 0xFF) << 8);
                    } else if (id.equals("data")) {
                        start = body;
                        size = chunkSize;
                        if (start + size > ch.size()) size = ch.size() - start;
                        break;
                    }
                    pos = body + (int) ((chunkSize + 1) & ~1L);
                }
                if (start < 0 || fc <= 0 || rate <= 0 || fbits <= 0)
                    throw new IOException("WAV has no audio data");
                if (fmtTag != 1 && fmtTag != 3)
                    throw new IOException("Unsupported WAV encoding (" + fmtTag + ")");
                if (fmtTag == 3 && fbits != 32)
                    throw new IOException("Unsupported WAV float size");
                this.channel = ch;
                this.channels = fc;
                this.sampleRate = rate;
                this.bits = fbits;
                this.floatPcm = fmtTag == 3;
                this.blockAlign = align > 0 ? align : fc * ((fbits + 7) / 8);
                this.dataStart = start;
                this.dataSize = size;
                this.dataPos = 0;
                ok = true;
            } finally {
                if (!ok) ch.close();
            }
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }

        @Override public long durationMs() {
            return blockAlign > 0 ? dataSize / blockAlign * 1000L / sampleRate : 0;
        }

        @Override public int read(byte[] buf, int off, int len) throws IOException {
            while (queue.size() < len && dataPos < dataSize) {
                int toRead = (int) Math.min(raw.length, dataSize - dataPos);
                toRead = toRead / blockAlign * blockAlign;
                if (toRead <= 0) break;
                ByteBuffer bb = ByteBuffer.wrap(raw, 0, toRead);
                int got = 0;
                while (got < toRead) {
                    int n = channel.read(bb, dataStart + dataPos + got);
                    if (n <= 0) break;
                    got += n;
                }
                got = got / blockAlign * blockAlign;
                if (got <= 0) break;
                dataPos += got;
                if (floatPcm) {
                    byte[] out = new byte[got / 4 * 2];
                    int frames = got / blockAlign;
                    int o = 0;
                    for (int f = 0; f < frames; f++) {
                        for (int c = 0; c < channels; c++) {
                            int p = f * blockAlign + c * 4;
                            float v = Float.intBitsToFloat((raw[p] & 0xFF) | ((raw[p + 1] & 0xFF) << 8)
                                    | ((raw[p + 2] & 0xFF) << 16) | ((raw[p + 3] & 0xFF) << 24));
                            int s = Math.max(-32768, Math.min(32767, Math.round(v * 32767f)));
                            out[o++] = (byte) (s & 0xFF);
                            out[o++] = (byte) ((s >> 8) & 0xFF);
                        }
                    }
                    queue.write(out);
                } else {
                    queue.write(to16Le(raw, got, bits, channels, true, false));
                }
            }
            int n = queue.read(buf, off, len);
            if (n > 0) return n;
            return dataPos >= dataSize && queue.size() == 0 ? -1 : 0;
        }

        @Override public void seekTo(long ms) {
            long frames = Math.max(0, ms) * sampleRate / 1000L;
            long bytePos = Math.min(dataSize, frames * blockAlign);
            dataPos = bytePos / blockAlign * blockAlign;
            queue.clear();
        }

        @Override public void close() throws IOException { channel.close(); }
    }

    // ---- MP3 (JLayer) -----------------------------------------------------

    private static final class Mp3Source implements PcmSource {
        private final File file;
        private BufferedInputStream input;
        private Bitstream bitstream;
        private Decoder decoder = new Decoder();
        private int sampleRate, channels;
        private long durationMs;
        private boolean eof;
        private final PcmQueue queue = new PcmQueue();

        Mp3Source(Path path) throws IOException {
            this.file = path.toFile();
            openStream();
            try {
                Header first = bitstream.readFrame();
                if (first == null) {
                    closeStream();
                    throw new IOException("No MP3 audio frames found");
                }
                sampleRate = first.frequency();
                channels = first.mode() == Header.SINGLE_CHANNEL ? 1 : 2;
                bitstream.closeFrame();
                long totalMs = 0;
                Header header;
                while ((header = bitstream.readFrame()) != null) {
                    totalMs += Math.round(header.ms_per_frame());
                    bitstream.closeFrame();
                }
                durationMs = totalMs;
            } catch (javazoom.jl.decoder.BitstreamException e) {
                closeStream();
                throw new IOException("Could not read MP3: " + TextUtil.describe(e));
            }
            closeStream();
            openStream();
        }

        private void openStream() {
            try {
                input = new BufferedInputStream(new FileInputStream(file), 65536);
            } catch (IOException e) {
                input = null;
                bitstream = null;
                eof = true;
                return;
            }
            bitstream = new Bitstream(input);
            decoder = new Decoder();
            eof = false;
        }

        private void closeStream() {
            try { if (bitstream != null) bitstream.close(); } catch (Exception ignored) { }
            try { if (input != null) input.close(); } catch (Exception ignored) { }
            bitstream = null;
            input = null;
        }

        private void append(SampleBuffer sb) {
            queue.write(shortsToLe16(sb.getBuffer(), sb.getBufferLength()));
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }
        @Override public long durationMs() { return durationMs; }

        private void decodeMore() {
            if (eof || bitstream == null) { eof = true; return; }
            Header header;
            try {
                header = bitstream.readFrame();
            } catch (Exception e) {
                eof = true;
                return;
            }
            if (header == null) { eof = true; return; }
            try {
                SampleBuffer sb = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                if (sb != null) {
                    if (sb.getSampleFrequency() > 0) sampleRate = sb.getSampleFrequency();
                    if (sb.getChannelCount() > 0) channels = sb.getChannelCount();
                    append(sb);
                }
            } catch (Exception badFrame) {
                // skip a damaged frame
            } finally {
                bitstream.closeFrame();
            }
        }

        @Override public int read(byte[] buf, int off, int len) {
            while (queue.size() < len && !eof) decodeMore();
            int n = queue.read(buf, off, len);
            if (n > 0) return n;
            return eof ? -1 : 0;
        }

        @Override public void seekTo(long ms) {
            queue.clear();
            closeStream();
            openStream();
            long targetBytes = Math.max(0, ms) * sampleRate / 1000L * channels * 2L;
            byte[] tmp = new byte[8192];
            long skipped = 0;
            while (skipped < targetBytes && !eof) {
                while (queue.size() == 0 && !eof) decodeMore();
                int n = queue.read(tmp, 0, (int) Math.min(tmp.length, targetBytes - skipped));
                if (n <= 0) break;
                skipped += n;
            }
        }

        @Override public void close() { closeStream(); }
    }

    // ---- FLAC (jflac) -----------------------------------------------------

    private static final class FlacSource implements PcmSource {
        private final AudioInputStream stream;
        private final int sampleRate;
        private final int channels;
        private final long durationMs;
        private final int bits;
        private final boolean signed;
        private final boolean bigEndian;
        private final int frameSize;
        private final byte[] raw = new byte[16384];
        private final PcmQueue queue = new PcmQueue();

        FlacSource(Path file) throws IOException {
            AudioInputStream in;
            try {
                // jflac's file reader report a FLAC-encoded AudioFormat, so read the
                // stream info through it and build the 16-bit PCM stream ourselves.
                FlacAudioFileReader reader = new FlacAudioFileReader();
                javax.sound.sampled.AudioFileFormat aff = reader.getAudioFileFormat(file.toFile());
                javax.sound.sampled.AudioFormat src = aff.getFormat();
                sampleRate = Math.round(src.getSampleRate());
                channels = Math.max(1, src.getChannels());
                bits = 16;
                signed = true;
                bigEndian = false;
                frameSize = channels * 2;
                javax.sound.sampled.AudioFormat pcm = new javax.sound.sampled.AudioFormat(
                        javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED,
                        sampleRate, 16, channels, frameSize, Math.max(1, sampleRate), false);
                InputStream rawIn = new BufferedInputStream(Files.newInputStream(file), 65536);
                in = new org.jflac.sound.spi.Flac2PcmAudioInputStream(rawIn, pcm, file.toFile().length());
                long frames = aff.getFrameLength();
                durationMs = frames > 0 && sampleRate > 0 ? frames * 1000L / sampleRate : 0;
            } catch (UnsupportedAudioFileException e) {
                throw new IOException("Could not read FLAC: " + TextUtil.describe(e));
            }
            if (in == null) throw new IOException("FLAC decoder returned no stream");
            stream = in;
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }
        @Override public long durationMs() { return durationMs; }

        @Override public int read(byte[] buf, int off, int len) throws IOException {
            while (queue.size() < len) {
                int want = raw.length / frameSize * frameSize;
                int got = stream.read(raw, 0, want);
                if (got <= 0) break;
                got = got / frameSize * frameSize;
                if (got <= 0) break;
                if (bits == 16 && signed && !bigEndian) queue.write(raw, 0, got);
                else queue.write(to16Le(raw, got, bits, channels, signed, bigEndian));
            }
            int n = queue.read(buf, off, len);
            if (n > 0) return n;
            return -1;
        }

        @Override public void seekTo(long ms) throws IOException {
            queue.clear();
            long targetFrame = Math.max(0, ms) * sampleRate / 1000L;
            long targetBytes = targetFrame * frameSize;
            long total = 0;
            try {
                while (total < targetBytes) {
                    long skipped = stream.skip(targetBytes - total);
                    if (skipped <= 0) break;
                    total += skipped;
                }
            } catch (IOException unsupportedSkip) {
                // RingedAudioInputStream does not support skip; decode and discard.
            }
            long remaining = targetBytes - total;
            while (remaining > 0) {
                int want = (int) Math.min(raw.length, remaining);
                want = want / frameSize * frameSize;
                if (want <= 0) break;
                int n = stream.read(raw, 0, want);
                if (n <= 0) break;
                remaining -= (n / frameSize) * frameSize;
            }
        }

        @Override public void close() throws IOException { stream.close(); }
    }

    // ---- OGG Vorbis (LWJGL STBVorbis) ------------------------------------

    private static final class OggSource implements PcmSource {
        private final long handle;
        private final int sampleRate;
        private final int channels;
        private final long durationMs;
        private final ShortBuffer shortBuf;
        private final byte[] bytesOut;
        private final PcmQueue queue = new PcmQueue();

        OggSource(Path file) throws IOException {
            int[] err = new int[1];
            long h = STBVorbis.stb_vorbis_open_filename(file.toAbsolutePath().toString(), err, null);
            if (h == 0L) {
                try {
                    byte[] data = Files.readAllBytes(file);
                    ByteBuffer bb = ByteBuffer.allocateDirect(data.length);
                    bb.put(data).flip();
                    h = STBVorbis.stb_vorbis_open_memory(bb, err, null);
                } catch (Throwable ignored) { }
            }
            if (h == 0L) throw new IOException("Could not decode OGG Vorbis (error " + err[0] + ")");
            handle = h;
            STBVorbisInfo info = STBVorbisInfo.malloc();
            try {
                STBVorbis.stb_vorbis_get_info(handle, info);
                channels = info.channels();
                sampleRate = info.sample_rate();
            } finally {
                info.free();
            }
            if (channels <= 0 || sampleRate <= 0) {
                STBVorbis.stb_vorbis_close(handle);
                throw new IOException("Invalid OGG Vorbis header");
            }
            int samples = STBVorbis.stb_vorbis_stream_length_in_samples(handle);
            durationMs = samples > 0 ? samples * 1000L / sampleRate : 0;
            shortBuf = ByteBuffer.allocateDirect(4096 * channels * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            bytesOut = new byte[4096 * channels * 2];
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }
        @Override public long durationMs() { return durationMs; }

        @Override public int read(byte[] buf, int off, int len) {
            while (queue.size() < len) {
                shortBuf.clear();
                int frames = STBVorbis.stb_vorbis_get_samples_short_interleaved(handle, channels, shortBuf);
                if (frames <= 0) break;
                shortBuf.rewind();
                int samples = frames * channels;
                for (int i = 0; i < samples; i++) {
                    short s = shortBuf.get();
                    bytesOut[i * 2] = (byte) (s & 0xFF);
                    bytesOut[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
                queue.write(bytesOut, 0, samples * 2);
            }
            int n = queue.read(buf, off, len);
            return n > 0 ? n : -1;
        }

        @Override public void seekTo(long ms) {
            queue.clear();
            long frame = Math.max(0, ms) * sampleRate / 1000L;
            if (frame > Integer.MAX_VALUE) frame = Integer.MAX_VALUE;
            STBVorbis.stb_vorbis_seek(handle, (int) frame);
        }

        @Override public void close() { STBVorbis.stb_vorbis_close(handle); }
    }

    // ---- M4A/AAC (jcodec MP4 demuxer) ------------------------------------

    private static final class Mp4Source implements PcmSource {
        private final FileChannelWrapper channel;
        private final MP4Demuxer demuxer;
        private final DemuxerTrack track;
        private final AACDecoder decoder;
        private final int sampleRate;
        private final int channels;
        private final long durationMs;
        private final PcmQueue queue = new PcmQueue();
        private long framesDecoded;
        private boolean eof;
        private int consecutiveErrors;

        private static final class Parts {
            FileChannelWrapper channel;
            MP4Demuxer demuxer;
            DemuxerTrack track;
            AACDecoder decoder;
            int sampleRate, channels;
            long durationMs;
        }

        Mp4Source(Path file) throws IOException {
            Parts p = openParts(file);
            channel = p.channel;
            demuxer = p.demuxer;
            track = p.track;
            decoder = p.decoder;
            sampleRate = p.sampleRate;
            channels = Math.max(1, p.channels);
            durationMs = p.durationMs;
        }

        private static Parts openParts(Path file) throws IOException {
            FileChannelWrapper ch = null;
            MP4Demuxer dem = null;
            boolean ok = false;
            try {
                ch = NIOUtils.readableChannel(file.toFile());
                dem = MP4Demuxer.createMP4Demuxer(ch);
                List<DemuxerTrack> audio = dem.getAudioTracks();
                if (audio == null || audio.isEmpty())
                    throw new IOException("No audio track in this M4A file");
                DemuxerTrack tr = audio.get(0);
                DemuxerTrackMeta meta = tr.getMeta();
                ByteBuffer priv = meta != null ? meta.getCodecPrivate() : null;
                if (priv == null || priv.remaining() == 0) {
                    Packet probe = tr.nextFrame();
                    if (probe == null) throw new IOException("Empty AAC track");
                    ADTSParser.Header h = ADTSParser.read(probe.getData().duplicate());
                    if (h == null) throw new IOException("AAC track has no decoder config");
                    priv = ADTSParser.adtsToStreamInfo(h);
                    // Restart the track from the beginning by reopening the demuxer.
                    dem.close();
                    ch.close();
                    ch = NIOUtils.readableChannel(file.toFile());
                    dem = MP4Demuxer.createMP4Demuxer(ch);
                    tr = dem.getAudioTracks().get(0);
                }
                Parts p = new Parts();
                p.decoder = new AACDecoder(priv.duplicate());
                p.channel = ch;
                p.demuxer = dem;
                p.track = tr;
                int sr = 44100, chn = 2;
                if (meta != null && meta.getAudioCodecMeta() != null
                        && meta.getAudioCodecMeta().getSampleRate() > 0) {
                    sr = meta.getAudioCodecMeta().getSampleRate();
                    chn = meta.getAudioCodecMeta().getChannelCount();
                }
                p.sampleRate = sr;
                p.channels = chn;
                long dur = 0;
                if (meta != null && meta.getTotalDuration() > 0) {
                    double secs = meta.getTotalDuration();
                    if (secs < 1_000_000) dur = Math.round(secs * 1000.0);
                }
                p.durationMs = dur;
                ok = true;
                return p;
            } catch (IOException e) {
                try { if (dem != null) dem.close(); } catch (Exception ignored) { }
                try { if (ch != null) ch.close(); } catch (Exception ignored) { }
                throw e;
            } catch (Exception e) {
                try { if (dem != null) dem.close(); } catch (Exception ignored) { }
                try { if (ch != null) ch.close(); } catch (Exception ignored) { }
                throw new IOException("Could not read M4A/AAC: " + TextUtil.describe(e));
            } finally {
                if (!ok) {
                    try { if (dem != null) dem.close(); } catch (Exception ignored) { }
                    try { if (ch != null) ch.close(); } catch (Exception ignored) { }
                }
            }
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }
        @Override public long durationMs() { return durationMs; }

        private AudioBuffer decodeNext() {
            try {
                while (true) {
                    Packet packet = track.nextFrame();
                    if (packet == null) return null;
                    ByteBuffer data = packet.getData();
                    if (data == null || data.remaining() == 0) continue;
                    try {
                        AudioBuffer ab = decoder.decodeFrame(data.duplicate(), null);
                        consecutiveErrors = 0;
                        if (ab != null) return ab;
                    } catch (Throwable t) {
                        if (++consecutiveErrors > 40) return null;
                    }
                }
            } catch (Throwable t) {
                return null;
            }
        }

        @Override public int read(byte[] buf, int off, int len) {
            while (queue.size() < len && !eof) {
                AudioBuffer ab = decodeNext();
                if (ab == null) { eof = true; break; }
                ByteBuffer data = ab.getData();
                if (data == null || data.remaining() == 0) continue;
                int bits = 16;
                boolean bigEndian = false;
                int ch = channels;
                if (ab.getFormat() != null) {
                    bits = ab.getFormat().getSampleSizeInBits();
                    bigEndian = ab.getFormat().isBigEndian();
                    ch = Math.max(1, ab.getFormat().getChannels());
                }
                byte[] raw = new byte[data.remaining()];
                data.duplicate().get(raw);
                byte[] bytes;
                if (!bigEndian && bits == 16 && ch == channels) {
                    bytes = raw;
                } else {
                    bytes = to16Le(raw, raw.length, bits, ch, true, bigEndian);
                    if (ch != channels) {
                        // Channel count changed mid-stream: keep it safe by dropping the frame.
                        continue;
                    }
                }
                framesDecoded += bytes.length / (channels * 2L);
                queue.write(bytes);
            }
            int n = queue.read(buf, off, len);
            if (n > 0) return n;
            return eof ? -1 : 0;
        }

        @Override public void seekTo(long ms) {
            if (ms <= 0) return;
            long targetBytes = Math.max(0, ms) * sampleRate / 1000L * channels * 2L;
            long current = framesDecoded * channels * 2L;
            if (targetBytes <= current) return;   // forward-only skip
            queue.clear();
            byte[] discard = new byte[16384];
            long need = targetBytes - current;
            while (need > 0) {
                int n = read(discard, 0, (int) Math.min(discard.length, need));
                if (n <= 0) break;
                need -= n;
            }
        }

        @Override public void close() {
            try { demuxer.close(); } catch (Exception ignored) { }
            try { channel.close(); } catch (Exception ignored) { }
        }
    }

    // ---- Raw ADTS AAC -----------------------------------------------------

    private static final class AdtsSource implements PcmSource {
        private final byte[] data;
        private final int[] offsets;
        private final int[] lengths;
        private final AACDecoder decoder;
        private final int sampleRate;
        private final int channels;
        private int index;
        private final PcmQueue queue = new PcmQueue();
        private boolean eof;

        AdtsSource(Path file) throws IOException {
            data = Files.readAllBytes(file);
            List<int[]> list = new ArrayList<>();
            int p = 0, sr = 44100, ch = 2;
            boolean haveInfo = false;
            while (p + 7 <= data.length && list.size() < 500000) {
                if ((data[p] & 0xFF) != 0xFF || (data[p + 1] & 0xF6) != 0xF0) { p++; continue; }
                int len = ((data[p + 3] & 0x03) << 11) | ((data[p + 4] & 0xFF) << 3) | ((data[p + 5] & 0xE0) >> 5);
                if (len < 7 || p + len > data.length) { p++; continue; }
                if (!haveInfo) {
                    int sfIndex = (data[p + 2] & 0x3C) >> 2;
                    int[] rates = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050,
                            16000, 12000, 11025, 8000, 7350, 0, 0, 0};
                    if (sfIndex < rates.length && rates[sfIndex] > 0) sr = rates[sfIndex];
                    ch = ((data[p + 2] & 0x01) << 2) | ((data[p + 3] & 0xC0) >> 6);
                    haveInfo = true;
                }
                list.add(new int[]{p, len});
                p += len;
            }
            if (list.isEmpty()) throw new IOException("No AAC frames found");
            offsets = new int[list.size()];
            lengths = new int[list.size()];
            for (int i = 0; i < list.size(); i++) {
                offsets[i] = list.get(i)[0];
                lengths[i] = list.get(i)[1];
            }
            sampleRate = sr;
            channels = Math.max(1, ch);
            ByteBuffer first = ByteBuffer.allocateDirect(lengths[0]);
            first.put(data, offsets[0], lengths[0]).flip();
            try {
                decoder = new AACDecoder(first);
            } catch (Exception e) {
                throw new IOException("Could not read AAC: " + TextUtil.describe(e));
            }
        }

        @Override public int sampleRate() { return sampleRate; }
        @Override public int channels() { return channels; }

        @Override public long durationMs() {
            return offsets.length * 1024L * 1000L / Math.max(1, sampleRate);
        }

        private AudioBuffer decodeNext() {
            while (index < offsets.length) {
                int i = index++;
                ByteBuffer frame = ByteBuffer.allocateDirect(lengths[i]);
                frame.put(data, offsets[i], lengths[i]).flip();
                try {
                    AudioBuffer ab = decoder.decodeFrame(frame, null);
                    if (ab != null) return ab;
                } catch (Throwable ignored) { }
            }
            return null;
        }

        @Override public int read(byte[] buf, int off, int len) {
            while (queue.size() < len && !eof) {
                AudioBuffer ab = decodeNext();
                if (ab == null) { eof = true; break; }
                ByteBuffer d = ab.getData();
                if (d == null || d.remaining() == 0) continue;
                int bits = 16, ch = channels;
                boolean bigEndian = false;
                if (ab.getFormat() != null) {
                    bits = ab.getFormat().getSampleSizeInBits();
                    bigEndian = ab.getFormat().isBigEndian();
                    ch = Math.max(1, ab.getFormat().getChannels());
                }
                byte[] raw = new byte[d.remaining()];
                d.duplicate().get(raw);
                if (!bigEndian && bits == 16 && ch == channels) queue.write(raw);
                else if (ch == channels) queue.write(to16Le(raw, raw.length, bits, ch, true, bigEndian));
            }
            int n = queue.read(buf, off, len);
            if (n > 0) return n;
            return eof ? -1 : 0;
        }

        @Override public void seekTo(long ms) {
            queue.clear();
            eof = false;
            long targetFrame = Math.max(0, ms) * sampleRate / 1024L / 1000L;
            index = (int) Math.min(offsets.length, targetFrame);
        }

        @Override public void close() { }
    }
}
