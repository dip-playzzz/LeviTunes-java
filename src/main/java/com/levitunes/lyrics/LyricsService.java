package com.levitunes.lyrics;

import com.levitunes.util.TextUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Synced lyrics lookup on LRCLIB (https://lrclib.net) and LRC parsing. */
public final class LyricsService {
    public static final class Line {
        public final int timeMs;
        public final String text;

        public Line(int timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    private LyricsService() { }

    public static List<Line> loadLrcFile(Path path) throws IOException {
        byte[] data = Files.readAllBytes(path);
        return parseLrc(new String(data, StandardCharsets.UTF_8));
    }

    /** Same lookup order as v1.12.4 YtBridge.findSyncedLyrics; null when none found. */
    public static String findSyncedLyrics(String artist, String title, int seconds) throws IOException {
        String track = stripDecorations(title == null ? "" : title);
        String by = TextUtil.clean(artist == null ? "" : artist, 80);
        // "Artist - Song" titles: prefer the artist written in the title.
        String titleArtist = "";
        int dash = track.indexOf(" - ");
        if (dash > 0 && dash < track.length() - 3) {
            titleArtist = track.substring(0, dash).trim();
            track = track.substring(dash + 3).trim();
        }
        if (track.isEmpty()) return null;
        String dur = seconds > 0 ? "&duration=" + seconds : "";
        String[] artists = titleArtist.isEmpty() ? new String[]{by} : new String[]{titleArtist, by};
        for (String a : artists) {
            if (a.isEmpty()) continue;
            String body = httpGet("https://lrclib.net/api/get?artist_name=" + enc(a)
                    + "&track_name=" + enc(track) + dur);
            String lrc = jsonString(body, "syncedLyrics");
            if (lrc != null) return lrc;
        }
        for (String q : new String[]{(artists[0].isEmpty() ? "" : artists[0] + " ") + track, track}) {
            String body = httpGet("https://lrclib.net/api/search?q=" + enc(q));
            String lrc = jsonString(body, "syncedLyrics");
            if (lrc != null) return lrc;
        }
        return null;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** Removes "(Official Video)", "[HD]", "- Topic" style noise from titles. */
    static String stripDecorations(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]", " ");
        s = s.replaceAll("(?i)\\s*-\\s*topic\\s*$", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** GET returning the body, or null on 404 / other HTTP errors. */
    private static String httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent",
                    "LeviTunes/0.1 (https://github.com/dip-playzzz/LeviTunes)");
            int code = c.getResponseCode();
            if (code != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0 && buf.size() < 2_000_000) buf.write(chunk, 0, n);
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    /** First non-null string value of "key" in a JSON object/array body, or null. */
    private static String jsonString(String body, String key) {
        if (body == null) return null;
        String needle = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int k = body.indexOf(needle, from);
            if (k < 0) return null;
            int i = k + needle.length();
            while (i < body.length() && (body.charAt(i) == ' ' || body.charAt(i) == ':')) i++;
            if (i < body.length() && body.charAt(i) == '"') {
                StringBuilder sb = new StringBuilder();
                for (i++; i < body.length(); i++) {
                    char c = body.charAt(i);
                    if (c == '"') break;
                    if (c == '\\' && i + 1 < body.length()) {
                        char e = body.charAt(++i);
                        switch (e) {
                            case 'n' -> sb.append('\n');
                            case 't' -> sb.append(' ');
                            case 'r' -> { }
                            case 'u' -> {
                                if (i + 4 < body.length()) {
                                    try {
                                        sb.append((char) Integer.parseInt(body.substring(i + 1, i + 5), 16));
                                    } catch (NumberFormatException ignored) { }
                                    i += 4;
                                }
                            }
                            default -> sb.append(e);
                        }
                    } else {
                        sb.append(c);
                    }
                }
                String value = sb.toString();
                if (!value.trim().isEmpty()) return value;
            }
            from = k + needle.length();
        }
    }

    /** Parses "[mm:ss.xx] text" lines (several timestamps per line allowed). */
    public static List<Line> parseLrc(String lrc) {
        List<Line> out = new ArrayList<>();
        if (lrc == null) return out;
        for (String raw : lrc.split("\n")) {
            String line = raw.trim();
            List<Integer> times = new ArrayList<>();
            while (line.startsWith("[")) {
                int close = line.indexOf(']');
                if (close < 0) break;
                int ms = parseStamp(line.substring(1, close));
                if (ms >= 0) times.add(ms);
                line = line.substring(close + 1);
            }
            if (times.isEmpty()) continue;      // [ar:..] / [ti:..] metadata
            String text = TextUtil.clean(line.trim(), 90);
            for (int ms : times) out.add(new Line(ms, text));
            if (out.size() >= 400) break;
        }
        out.sort(Comparator.comparingInt(a -> a.timeMs));
        return out;
    }

    private static int parseStamp(String s) {
        try {
            int colon = s.indexOf(':');
            if (colon <= 0) return -1;
            int min = Integer.parseInt(s.substring(0, colon));
            double sec = Double.parseDouble(s.substring(colon + 1));
            return (int) Math.round((min * 60 + sec) * 1000);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Last line whose timestamp has been reached (with a small lookahead). */
    public static int currentIndex(List<Line> lines, long positionMs) {
        int current = -1;
        if (lines == null) return current;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= positionMs + 200) current = i;
            else break;
        }
        return current;
    }
}
