package com.levitunes.online;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Reads a YouTube stream in 1 MB pieces with Range requests (the way YouTube expects). */
public final class RangedStream extends InputStream {
    private static final int PIECE = 1_048_576;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0";
    private final String url;
    private long pos;
    private long total = -1;
    private boolean whole;      // the server answered 200 and sent everything
    private boolean eof;
    private HttpURLConnection conn;
    private InputStream cur;
    private long curGot;
    private volatile boolean closed;

    public RangedStream(String url) { this.url = url; }

    private boolean open() throws IOException {
        if (eof || closed) return false;
        if (total >= 0 && pos >= total) { eof = true; return false; }
        conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Range", "bytes=" + pos + "-" + (pos + PIECE - 1));
        int code = conn.getResponseCode();
        if (code != 200 && code != 206) throw new IOException("HTTP " + code);
        if (total < 0) {
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null && cr.indexOf('/') > 0) {
                try { total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim()); }
                catch (NumberFormatException e) { total = -1; }
            } else if (code == 200) {
                total = conn.getContentLengthLong();
            }
        }
        whole = code == 200;
        cur = conn.getInputStream();
        curGot = 0;
        return true;
    }

    private void closePiece() {
        try { if (cur != null) cur.close(); } catch (IOException ignored) { }
        if (conn != null) conn.disconnect();
        cur = null;
        conn = null;
    }

    @Override public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n <= 0 ? -1 : one[0] & 0xFF;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        while (true) {
            if (closed) return -1;
            if (cur == null && !open()) return -1;
            int n = cur.read(b, off, len);
            if (n > 0) { pos += n; curGot += n; return n; }
            closePiece();                 // end of this piece
            if (whole || curGot == 0) { eof = true; return -1; }
            if (total < 0 && curGot < PIECE) { eof = true; return -1; }
        }
    }

    @Override public void close() {
        closed = true;
        closePiece();
    }
}
