package com.levitunes.audio;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * A small WebM (Matroska) reader that returns the Opus packets of the first audio
 * track. It only understands what YouTube's audio-only WebM files contain.
 */
final class WebmOpusReader {
    private static final long SEGMENT = 0x18538067L, CLUSTER = 0x1F43B675L, BLOCK_GROUP = 0xA0L,
            TRACKS = 0x1654AE6BL, TRACK_ENTRY = 0xAEL, SIMPLE_BLOCK = 0xA3L, BLOCK = 0xA1L,
            CODEC_PRIVATE = 0x63A2L,
            INFO = 0x1549A966L, TIMECODE_SCALE = 0x2AD7B1L, DURATION = 0x4489L;

    private final InputStream in;
    int channels = 2;
    int preSkip = 312;
    boolean gotHead;
    long timecodeScale = 1_000_000L;   // nanoseconds per tick
    double durationTicks;

    /** Length in ms from the file header, 0 when unknown. */
    long durationMs() { return (long) (durationTicks * timecodeScale / 1_000_000.0); }

    WebmOpusReader(InputStream raw) { this.in = new BufferedInputStream(raw, 1 << 16); }

    /** Next Opus packet, or null at the end of the file. */
    byte[] next() throws IOException {
        while (true) {
            long id = readId();
            if (id < 0) return null;
            long size = readSize();
            if (id == SEGMENT || id == CLUSTER || id == BLOCK_GROUP || id == TRACKS || id == TRACK_ENTRY || id == INFO)
                continue;                                   // look inside
            if (size < 0) throw new IOException("unknown-size element " + Long.toHexString(id));
            if (id == SIMPLE_BLOCK || id == BLOCK) {
                byte[] data = readBytes(size);
                byte[] packet = blockPayload(data);
                if (packet != null) return packet;
            } else if (id == CODEC_PRIVATE) {
                byte[] d = readBytes(size);
                if (d.length >= 12 && d[0] == 'O' && d[1] == 'p' && d[2] == 'u' && d[3] == 's'
                        && d[4] == 'H' && d[5] == 'e' && d[6] == 'a' && d[7] == 'd') {
                    channels = d[9] & 0xFF;
                    preSkip = (d[10] & 0xFF) | ((d[11] & 0xFF) << 8);
                    gotHead = true;
                }
            } else if (id == TIMECODE_SCALE) {
                byte[] d = readBytes(size);
                long v = 0;
                for (byte b : d) v = (v << 8) | (b & 0xFF);
                if (v > 0) timecodeScale = v;
            } else if (id == DURATION) {
                byte[] d = readBytes(size);
                if (d.length == 4) durationTicks = Float.intBitsToFloat(
                        ((d[0] & 0xFF) << 24) | ((d[1] & 0xFF) << 16) | ((d[2] & 0xFF) << 8) | (d[3] & 0xFF));
                else if (d.length == 8) {
                    long v = 0;
                    for (byte b : d) v = (v << 8) | (b & 0xFF);
                    durationTicks = Double.longBitsToDouble(v);
                }
            } else {
                skip(size);
            }
        }
    }

    private static byte[] blockPayload(byte[] d) {
        // track number (EBML varint), 2 bytes timecode, 1 byte flags, then the frame
        if (d.length < 4) return null;
        int len = Integer.numberOfLeadingZeros(d[0] & 0xFF) - 24 + 1;
        if (len < 1 || len > 8) return null;
        int at = len + 2;
        if (at >= d.length) return null;
        int flags = d[at++] & 0xFF;
        if (((flags >> 1) & 3) != 0) return null;           // laced blocks: not used for Opus here
        byte[] out = new byte[d.length - at];
        System.arraycopy(d, at, out, 0, out.length);
        return out;
    }

    private int readByte() throws IOException {
        int b = in.read();
        return b;
    }

    private long readId() throws IOException {
        int b = readByte();
        if (b < 0) return -1;
        int len = Integer.numberOfLeadingZeros(b) - 24 + 1;
        if (len < 1 || len > 4) throw new IOException("bad element id");
        long id = b;
        for (int i = 1; i < len; i++) {
            int n = readByte();
            if (n < 0) throw new EOFException();
            id = (id << 8) | n;
        }
        return id;
    }

    private long readSize() throws IOException {
        int b = readByte();
        if (b < 0) throw new EOFException();
        int len = Integer.numberOfLeadingZeros(b) - 24 + 1;
        if (len < 1 || len > 8) throw new IOException("bad element size");
        long v = b & (0xFF >> len);
        boolean allOnes = v == (0xFF >> len);
        for (int i = 1; i < len; i++) {
            int n = readByte();
            if (n < 0) throw new EOFException();
            if (n != 0xFF) allOnes = false;
            v = (v << 8) | n;
        }
        return allOnes ? -1 : v;
    }

    private byte[] readBytes(long size) throws IOException {
        if (size > 8_000_000) throw new IOException("element too large: " + size);
        byte[] d = new byte[(int) size];
        int got = 0;
        while (got < d.length) {
            int n = in.read(d, got, d.length - got);
            if (n < 0) throw new EOFException();
            got += n;
        }
        return d;
    }

    private void skip(long size) throws IOException {
        long left = size;
        byte[] junk = null;
        while (left > 0) {
            long n = in.skip(left);
            if (n <= 0) {
                if (junk == null) junk = new byte[8192];
                int r = in.read(junk, 0, (int) Math.min(junk.length, left));
                if (r < 0) throw new EOFException();
                n = r;
            }
            left -= n;
        }
    }
}
