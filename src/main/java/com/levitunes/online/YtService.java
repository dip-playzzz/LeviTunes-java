package com.levitunes.online;

import com.levitunes.LeviTunesMod;
import com.levitunes.lyrics.LyricsService;
import com.levitunes.util.TextUtil;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * YouTube Music access (search, playlists/albums, radio, stream resolving,
 * offline downloads, Spotify/Apple Music import) using NewPipeExtractor
 * v0.27.1, ported from v1.12.4 {@code ytbridge/YtBridge.java}.
 */
public final class YtService {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";
    public static final int MAX_RESULTS = 20;
    public static final int MAX_LIST_ITEMS = 200;
    public static final int IMPORT_CAP = 100;
    private static final long STREAM_CACHE_MS = 60L * 60 * 1000;
    private static final long MAX_DOWNLOAD_BYTES = 150L * 1024 * 1024;

    private static final Object INIT_LOCK = new Object();
    private static boolean initialised;

    private static final Map<String, Object[]> STREAM_CACHE = new HashMap<>();
    private static final Set<String> PREFETCHING = Collections.synchronizedSet(new HashSet<>());
    private static final ExecutorService PREFETCH_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LeviTunes-prefetch");
        t.setDaemon(true);
        return t;
    });

    private YtService() { }

    public static void ensureInit() {
        synchronized (INIT_LOCK) {
            if (initialised) return;
            NewPipe.init(new Dl(), Localization.fromLocale(Locale.US), new ContentCountry("US"));
            initialised = true;
        }
    }

    // ---- search -----------------------------------------------------------

    /** filter: 0 = songs, 1 = albums, 2 = playlists. */
    public static List<YtItem> search(String query, int filter) throws Exception {
        ensureInit();
        List<YtItem> found;
        if (filter == 1) {
            found = runSearch(query, YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS, YtItem.KIND_ALBUM);
        } else if (filter == 2) {
            found = runSearch(query, YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS, YtItem.KIND_PLAYLIST);
        } else {
            found = runSearch(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS, YtItem.KIND_SONG);
            if (found.isEmpty())
                found = runSearch(query, YoutubeSearchQueryHandlerFactory.VIDEOS, YtItem.KIND_SONG);
        }
        return found;
    }

    private static List<YtItem> runSearch(String query, String filter, int kind) throws Exception {
        SearchExtractor extractor = ServiceList.YouTube.getSearchExtractor(
                query, Collections.singletonList(filter), "");
        extractor.fetchPage();
        List<InfoItem> items = extractor.getInitialPage().getItems();
        List<YtItem> out = new ArrayList<>();
        for (InfoItem info : items) {
            YtItem item = new YtItem();
            item.kind = kind;
            if (kind == YtItem.KIND_SONG) {
                if (!(info instanceof StreamInfoItem stream)) continue;
                String id = videoId(stream.getUrl());
                if (id.isEmpty()) continue;
                item.id = id;
                item.title = TextUtil.clean(stream.getName(), 90);
                item.artist = TextUtil.clean(stream.getUploaderName(), 60);
                long d = stream.getDuration();
                item.seconds = d > 0 && d < 86400 ? (int) d : 0;
                item.thumb = pickThumb(stream.getThumbnails());
            } else {
                if (!(info instanceof PlaylistInfoItem list)) continue;
                String url = list.getUrl();
                if (url == null || url.isEmpty() || url.length() > 200) continue;
                item.id = url;
                item.title = TextUtil.clean(list.getName(), 90);
                item.artist = TextUtil.clean(list.getUploaderName(), 60);
                long n = list.getStreamCount();
                item.seconds = n > 0 && n < 100000 ? (int) n : 0;
                item.thumb = pickThumb(list.getThumbnails());
            }
            out.add(item);
            if (out.size() >= MAX_RESULTS) break;
        }
        return out;
    }

    // ---- albums / playlists by link ---------------------------------------

    public static final class ListResult {
        public final String title;
        public final List<YtItem> items;

        ListResult(String title, List<YtItem> items) {
            this.title = title;
            this.items = items;
        }
    }

    /**
     * Loads the tracks of a YouTube / YouTube Music playlist or album. Accepts a
     * playlist link, a watch link carrying list=..., a music.youtube.com browse
     * link, a single video link, or a bare playlist id. Up to 200 tracks.
     */
    public static ListResult openList(String link) throws Exception {
        ensureInit();
        String single = linkVideoId(link);
        if (!single.isEmpty()) {
            StreamInfo video = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + single);
            YtItem one = new YtItem();
            one.kind = YtItem.KIND_SONG;
            one.id = single;
            one.title = TextUtil.clean(video.getName(), 90);
            one.artist = TextUtil.clean(video.getUploaderName(), 60);
            long length = video.getDuration();
            one.seconds = length > 0 && length < 86400 ? (int) length : 0;
            one.thumb = pickThumb(video.getThumbnails());
            List<YtItem> list = new ArrayList<>();
            list.add(one);
            return new ListResult(one.title, list);
        }
        String url = normalizeListUrl(link);
        PlaylistInfo info;
        try {
            info = PlaylistInfo.getInfo(url);
        } catch (Throwable t) {
            String text = TextUtil.describe(t);
            if (text.contains("not accepted"))
                throw new IOException("That link is not a playlist or album", t);
            throw t;
        }
        List<YtItem> out = new ArrayList<>();
        String fallbackArtist = TextUtil.clean(info.getUploaderName(), 60);
        addTracks(out, info.getRelatedItems(), fallbackArtist);
        try {
            // Later pages are best effort: keep what loaded so far if one fails.
            Page next = info.getNextPage();
            int guard = 0;
            while (next != null && out.size() < MAX_LIST_ITEMS && guard++ < 12) {
                ListExtractor.InfoItemsPage<StreamInfoItem> page =
                        PlaylistInfo.getMoreItems(ServiceList.YouTube, url, next);
                addTracks(out, page.getItems(), fallbackArtist);
                next = page.getNextPage();
            }
        } catch (Throwable ignored) {
            // partial list
        }
        String title = TextUtil.clean(info.getName(), 60);
        if (out.isEmpty()) throw new IOException("This playlist has no playable songs");
        return new ListResult(title, out);
    }

    /** Video id of a link to a single video (no list=), or "". */
    private static String linkVideoId(String link) {
        String s = link == null ? "" : link.trim();
        if (!s.startsWith("http") || s.contains("list=")) return "";
        String id;
        int at = s.indexOf("youtu.be/");
        if (at >= 0) id = s.substring(at + 9);
        else if ((at = s.indexOf("/shorts/")) >= 0) id = s.substring(at + 8);
        else id = videoId(s);
        int end = 0;
        while (end < id.length()) {
            char c = id.charAt(end);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '-') end++;
            else break;
        }
        id = id.substring(0, end);
        return id.length() == 11 ? id : "";
    }

    private static void addTracks(List<YtItem> out, List<StreamInfoItem> items, String fallbackArtist) {
        if (items == null) return;
        for (StreamInfoItem stream : items) {
            if (out.size() >= MAX_LIST_ITEMS) return;
            String id = videoId(stream.getUrl());
            if (id.isEmpty()) continue;
            YtItem item = new YtItem();
            item.kind = YtItem.KIND_SONG;
            item.id = id;
            item.title = TextUtil.clean(stream.getName(), 90);
            String artist = TextUtil.clean(stream.getUploaderName(), 60);
            item.artist = artist.isEmpty() ? fallbackArtist : artist;
            long d = stream.getDuration();
            item.seconds = d > 0 && d < 86400 ? (int) d : 0;
            item.thumb = pickThumb(stream.getThumbnails());
            out.add(item);
        }
    }

    private static String normalizeListUrl(String link) {
        String s = link == null ? "" : link.trim();
        int at = s.indexOf("list=");
        if (at >= 0) {
            int end = at + 5;
            while (end < s.length()) {
                char c = s.charAt(end);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-') end++;
                else break;
            }
            String id = s.substring(at + 5, end);
            if (!id.isEmpty()) return "https://www.youtube.com/playlist?list=" + id;
        }
        if (s.startsWith("http")) return s;
        if (!s.isEmpty() && s.indexOf(' ') < 0 && s.indexOf('/') < 0)
            return "https://www.youtube.com/playlist?list=" + s;
        return s;
    }

    // ---- radio ------------------------------------------------------------

    /** YouTube's mix ("radio") for a video; the seed itself is left out. */
    public static List<YtItem> radio(String videoId) throws Exception {
        ensureInit();
        String seed = videoId == null ? "" : videoId.trim();
        if (seed.isEmpty()) throw new IOException("No seed video");
        PlaylistInfo info = PlaylistInfo.getInfo(
                "https://www.youtube.com/watch?v=" + seed + "&list=RD" + seed);
        List<YtItem> out = new ArrayList<>();
        addTracks(out, info.getRelatedItems(), "");
        for (int i = out.size() - 1; i >= 0; --i)
            if (out.get(i).id.equals(seed)) out.remove(i);
        return out;
    }

    // ---- stream resolving --------------------------------------------------

    private static String cachedUrl(String id) {
        synchronized (STREAM_CACHE) {
            Object[] hit = STREAM_CACHE.get(id);
            if (hit == null) return null;
            if (System.currentTimeMillis() > (Long) hit[1]) {
                STREAM_CACHE.remove(id);
                return null;
            }
            return (String) hit[0];
        }
    }

    private static void cacheUrl(String id, String url) {
        synchronized (STREAM_CACHE) {
            if (STREAM_CACHE.size() >= 24) STREAM_CACHE.clear();
            STREAM_CACHE.put(id, new Object[]{url, System.currentTimeMillis() + STREAM_CACHE_MS});
        }
    }

    public static final class ResolvedStream {
        public final String url;
        public final String note;
        public final boolean m4a;
        /** WebM/Opus: can be played while it downloads. */
        public final boolean webm;

        ResolvedStream(String url, String note, boolean m4a, boolean webm) {
            this.url = url;
            this.note = note;
            this.m4a = m4a;
            this.webm = webm;
        }
    }

    /** A playable audio URL, preferring M4A (AAC), verified by a probe. */
    public static ResolvedStream resolve(String id) throws Exception {
        ensureInit();
        String hit = cachedUrl(id);
        if (hit != null) return new ResolvedStream(hit, "", !isWebmUrl(hit), isWebmUrl(hit));
        StreamInfo info = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + id);
        List<AudioStream> candidates = new ArrayList<>();
        for (AudioStream s : info.getAudioStreams()) {
            if (!s.isUrl()) continue;
            int at = candidates.size();
            while (at > 0 && better(s, candidates.get(at - 1))) --at;
            candidates.add(at, s);
        }
        if (candidates.isEmpty()) throw new IOException("No playable audio stream");
        String firstProblem = "";
        boolean allNetwork = true;
        for (int i = 0; i < candidates.size() && i < 3; ++i) {
            AudioStream candidate = candidates.get(i);
            String url = candidate.getContent();
            String problem = probe(url);
            if (problem.isEmpty()) {
                cacheUrl(id, url);
                return new ResolvedStream(url, "", candidate.getFormat() == MediaFormat.M4A,
                        candidate.getFormat() == MediaFormat.WEBMA_OPUS);
            }
            if (firstProblem.isEmpty()) firstProblem = problem;
            if (!problem.startsWith("network")) allNetwork = false;
        }
        String note = allNetwork
                ? "cannot reach YouTube's servers (" + firstProblem + ")"
                : "YouTube refused the stream (" + firstProblem + ")";
        return new ResolvedStream(null, note, candidates.get(0).getFormat() == MediaFormat.M4A, false);
    }

    /** Looks a track up ahead of time (next in the list, top search result). */
    public static void prefetch(String id) {
        if (id == null || id.isEmpty() || cachedUrl(id) != null) return;
        if (!PREFETCHING.add(id)) return;
        PREFETCH_POOL.execute(() -> {
            try {
                resolve(id);
            } catch (Throwable ignored) {
                // a normal resolve will report the problem if the user plays it
            } finally {
                PREFETCHING.remove(id);
            }
        });
    }

    /** Returns "" when the first bytes of the stream can be fetched, else a reason. */
    private static String probe(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Range", "bytes=0-1");
            c.setRequestProperty("User-Agent", USER_AGENT);
            int code = c.getResponseCode();
            return code == 200 || code == 206 ? "" : "HTTP " + code;
        } catch (Throwable t) {
            return "network: " + TextUtil.describe(t);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** YouTube audio URLs carry mime=audio/webm (percent-encoded) for WebM/Opus streams. */
    static boolean isWebmUrl(String url) {
        return url.contains("mime=audio%2Fwebm") || url.contains("mime=audio/webm");
    }

    // WebM/Opus first: it can be decoded while it downloads. YouTube's M4A files are
    // fragmented DASH files that the jcodec reader cannot open, so M4A is only a fallback.
    private static boolean better(AudioStream a, AudioStream b) {
        boolean ao = a.getFormat() == MediaFormat.WEBMA_OPUS;
        boolean bo = b.getFormat() == MediaFormat.WEBMA_OPUS;
        if (ao != bo) return ao;
        return a.getAverageBitrate() > b.getAverageBitrate();
    }

    // ---- covers ------------------------------------------------------------

    /** Square-ish cover URL of about 226 px, or "". */
    public static String pickThumb(List<org.schabi.newpipe.extractor.Image> images) {
        if (images == null || images.isEmpty()) return "";
        String best = null, biggest = null;
        int bestW = Integer.MAX_VALUE, bigW = -2;
        for (org.schabi.newpipe.extractor.Image im : images) {
            String u = im.getUrl();
            if (u == null || u.isEmpty()) continue;
            int w = im.getWidth();
            if (biggest == null || w > bigW) {
                biggest = u;
                bigW = w;
            }
            if (w >= 120 && w < bestW) {
                best = u;
                bestW = w;
            }
        }
        String u = best != null ? best : biggest;
        if (u == null) return "";
        if (u.contains("googleusercontent.com") || u.contains("ggpht.com"))
            u = u.replaceAll("=[ws]\\d.*$", "=w226-h226-l90-rj");
        return u.length() > 400 ? "" : u;
    }

    /** Downloads the image at {@code url} to {@code dest} atomically; skips existing files. */
    public static void fetchToFile(String url, Path dest, long limit) throws IOException {
        if (Files.isRegularFile(dest) && Files.size(dest) > 0) return;
        if (dest.getParent() != null) Files.createDirectories(dest.getParent());
        Path tmp = dest.resolveSibling(dest.getFileName() + ".tmp");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(tmp.toFile())) {
                byte[] chunk = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(chunk)) > 0) {
                    total += n;
                    if (total > limit) throw new IOException("image too large");
                    os.write(chunk, 0, n);
                }
            }
            try {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            c.disconnect();
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }

    // ---- offline downloads --------------------------------------------------

    public interface DownloadProgress {
        void onProgress(int percent);
    }

    /**
     * Downloads the audio of video {@code id} as {@code <dir>/<id>.m4a} (or
     * .mka for WebM), plus {@code <id>.info} (title, artist, seconds),
     * {@code <id>.jpg} (cover) and {@code <id>.lrc} (synced lyrics). The audio
     * file is moved into place last so a half-finished download never shows up.
     */
    public static Path download(String id, Path folder, String title, String artist,
                                int seconds, String thumbUrl, DownloadProgress progress) throws Exception {
        ensureInit();
        Files.createDirectories(folder);
        StreamInfo info = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + id);
        List<AudioStream> candidates = new ArrayList<>();
        for (AudioStream s : info.getAudioStreams()) {
            if (!s.isUrl()) continue;
            int at = candidates.size();
            while (at > 0 && better(s, candidates.get(at - 1))) --at;
            candidates.add(at, s);
        }
        if (candidates.isEmpty()) throw new IOException("no audio stream");
        AudioStream chosen = null;
        String firstProblem = "";
        for (int i = 0; i < candidates.size() && i < 4 && chosen == null; ++i) {
            String problem = probe(candidates.get(i).getContent());
            if (problem.isEmpty()) chosen = candidates.get(i);
            else if (firstProblem.isEmpty()) firstProblem = problem;
        }
        if (chosen == null) throw new IOException("stream refused (" + firstProblem + ")");

        String ext = chosen.getFormat() == MediaFormat.M4A ? ".m4a" : ".mka";
        Path part = folder.resolve(id + ext + ".part");
        try {
            downloadStream(chosen.getContent(), part, progress);

            // Side files first, audio last.
            Files.writeString(folder.resolve(id + ".info"),
                    TextUtil.clean(title, 200) + "\n" + TextUtil.clean(artist, 120) + "\n"
                            + seconds + "\n", StandardCharsets.UTF_8);
            if (thumbUrl != null && !thumbUrl.isEmpty()) {
                try {
                    fetchToFile(thumbUrl, folder.resolve(id + ".jpg"), 1_500_000L);
                } catch (Throwable ignored) { }
            }
            try {
                String lrc = LyricsService.findSyncedLyrics(artist == null ? "" : artist,
                        title == null ? "" : title, seconds);
                if (lrc != null)
                    Files.writeString(folder.resolve(id + ".lrc"), lrc, StandardCharsets.UTF_8);
            } catch (Throwable ignored) { }

            Path finalFile = folder.resolve(id + ext);
            Files.deleteIfExists(finalFile);
            try {
                Files.move(part, finalFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(part, finalFile, StandardCopyOption.REPLACE_EXISTING);
            }
            if (progress != null) progress.onProgress(100);
            return finalFile;
        } catch (Throwable t) {
            try { Files.deleteIfExists(part); } catch (IOException ignored) { }
            if (t instanceof Exception e) throw e;
            throw new IOException(t);
        }
    }

    /**
     * Resolves video {@code id} and downloads its audio into {@code cacheDir}
     * (preferring M4A/AAC), returning the cached file. Reuses an existing file.
     */
    public static Path downloadCachedStream(String id, Path cacheDir) throws Exception {
        ensureInit();
        Files.createDirectories(cacheDir);
        Path m4a = cacheDir.resolve(id + ".m4a");
        if (Files.isRegularFile(m4a) && Files.size(m4a) > 0) return m4a;
        Path mka = cacheDir.resolve(id + ".mka");
        if (Files.isRegularFile(mka) && Files.size(mka) > 0) return mka;
        StreamInfo info = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + id);
        List<AudioStream> candidates = new ArrayList<>();
        for (AudioStream s : info.getAudioStreams()) {
            if (!s.isUrl()) continue;
            int at = candidates.size();
            while (at > 0 && better(s, candidates.get(at - 1))) --at;
            candidates.add(at, s);
        }
        if (candidates.isEmpty()) throw new IOException("No playable audio stream");
        AudioStream chosen = null;
        String firstProblem = "";
        for (int i = 0; i < candidates.size() && i < 4 && chosen == null; ++i) {
            String problem = probe(candidates.get(i).getContent());
            if (problem.isEmpty()) chosen = candidates.get(i);
            else if (firstProblem.isEmpty()) firstProblem = problem;
        }
        if (chosen == null) throw new IOException("stream refused (" + firstProblem + ")");
        String ext = chosen.getFormat() == MediaFormat.M4A ? ".m4a" : ".mka";
        Path part = cacheDir.resolve(id + ext + ".part");
        try {
            downloadStream(chosen.getContent(), part, null);
            Path dest = cacheDir.resolve(id + ext);
            try {
                Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            return dest;
        } catch (Throwable t) {
            try { Files.deleteIfExists(part); } catch (IOException ignored) { }
            if (t instanceof Exception e) throw e;
            throw new IOException(t);
        }
    }

    /** Ranged download (1 MB pieces, as YouTube expects), or one GET if ranges are ignored. */
    private static void downloadStream(String url, Path out, DownloadProgress progress) throws IOException {
        long total = -1;
        long pos = 0;
        try (OutputStream os = new FileOutputStream(out.toFile())) {
            byte[] chunk = new byte[16384];
            while (total < 0 || pos < total) {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                try {
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(20000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", USER_AGENT);
                    c.setRequestProperty("Range", "bytes=" + pos + "-" + (pos + 1_048_575));
                    int code = c.getResponseCode();
                    boolean whole = code == 200;
                    if (code != 200 && code != 206) throw new IOException("HTTP " + code);
                    if (total < 0) {
                        String cr = c.getHeaderField("Content-Range");
                        if (cr != null && cr.indexOf('/') > 0) {
                            try {
                                total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim());
                            } catch (NumberFormatException e) {
                                total = -1;
                            }
                        } else if (whole) {
                            total = c.getContentLengthLong();
                        }
                        if (total > MAX_DOWNLOAD_BYTES) throw new IOException("file too large");
                    }
                    long got = 0;
                    try (InputStream in = c.getInputStream()) {
                        int n;
                        while ((n = in.read(chunk)) > 0) {
                            os.write(chunk, 0, n);
                            got += n;
                            pos += n;
                            if (pos > MAX_DOWNLOAD_BYTES) throw new IOException("file too large");
                            if (total > 0 && progress != null)
                                progress.onProgress((int) Math.min(99, pos * 100 / total));
                        }
                    }
                    if (whole) break;
                    if (got == 0) break;
                    if (total < 0 && got < 1_048_576) break;
                } finally {
                    c.disconnect();
                }
            }
        }
        if (pos <= 0) throw new IOException("empty download");
    }

    // ---- playlist import (Spotify / Apple Music public links) ---------------

    public static final class ImportResult {
        public String name = "";
        public final List<YtItem> found = new ArrayList<>();
        public final List<String> missed = new ArrayList<>();
    }

    public interface ImportProgress {
        void onProgress(int done, int total, String name);

        boolean isCancelled();
    }

    public static ImportResult importPlaylist(String link, ImportProgress progress) throws Exception {
        ensureInit();
        List<String[]> tracks = new ArrayList<>();   // title, artist, seconds
        String lower = link.toLowerCase(Locale.ROOT);
        String name;
        if (lower.contains("spotify.")) {
            name = readSpotify(link, tracks);
        } else if (lower.contains("music.apple.com")) {
            name = readApple(link, tracks);
        } else {
            throw new IOException("Not a Spotify or Apple Music link");
        }
        if (progress != null && progress.isCancelled()) throw new ImportCancelledException();
        if (tracks.isEmpty())
            throw new IOException("No songs found on that page (private, or the page changed)");
        if (tracks.size() > IMPORT_CAP) tracks = new ArrayList<>(tracks.subList(0, IMPORT_CAP));
        ImportResult result = new ImportResult();
        result.name = TextUtil.clean(name, 60);
        int total = tracks.size();
        int done = 0;
        for (String[] tr : tracks) {
            if (progress != null && progress.isCancelled()) throw new ImportCancelledException();
            YtItem match = null;
            try {
                match = matchTrack(tr[0], tr[1], parseIntSafe(tr[2]));
            } catch (Throwable ignored) { }
            if (match != null) result.found.add(match);
            else result.missed.add(TextUtil.clean(tr[1].isEmpty() ? tr[0] : tr[0] + " - " + tr[1], 70));
            done++;
            if (progress != null) progress.onProgress(done, total, result.name);
        }
        if (result.found.isEmpty()) throw new IOException("No song could be matched");
        return result;
    }

    public static final class ImportCancelledException extends IOException {
        public ImportCancelledException() { super("Import cancelled"); }
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    private static boolean hasWord(String hay, String word) {
        return hay.toLowerCase(Locale.ROOT).contains(word);
    }

    private static YtItem matchTrack(String title, String artist, int seconds) throws Exception {
        String query = (title + " " + artist).trim();
        List<YtItem> found = runSearch(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS, YtItem.KIND_SONG);
        String nt = norm(title);
        String firstArtist = artist;
        int comma = firstArtist.indexOf(',');
        if (comma > 0) firstArtist = firstArtist.substring(0, comma);
        String na = norm(firstArtist);
        String[] bad = {"slowed", "sped up", "speed up", "reverb", "remix", "live", "cover",
                "karaoke", "instrumental", "nightcore", "8d", "lofi", "mashup"};
        YtItem best = null;
        int bestScore = -100;
        int rank = 0;
        for (YtItem it : found) {
            int score = 0;
            String ct = norm(it.title);
            String ca = norm(it.artist);
            if (!nt.isEmpty() && (ct.contains(nt) || nt.contains(ct))) score += 3;
            if (!na.isEmpty() && (ca.contains(na) || ct.contains(na))) score += 2;
            if (seconds > 0 && it.seconds > 0) {
                int diff = Math.abs(seconds - it.seconds);
                if (diff <= 4) score += 2;
                else if (diff <= 12) score += 1;
                else if (diff > 40) score -= 2;
            }
            for (String w : bad)
                if (hasWord(it.title, w) && !hasWord(title, w)) {
                    score -= 3;
                    break;
                }
            score -= rank;
            rank++;
            if (score > bestScore) {
                bestScore = score;
                best = it;
            }
            if (rank >= 6) break;
        }
        return bestScore >= 2 ? best : null;
    }

    private static String fetchPage(String url, StringBuilder finalUrl) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            int code = c.getResponseCode();
            if (finalUrl != null) finalUrl.append(c.getURL().toString());
            if (code != 200) throw new IOException("Page answered " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) > 0 && buf.size() < 8_000_000) buf.write(chunk, 0, n);
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    /** Value of a JSON string field inside one object text, unescaped; "" if absent. */
    private static String objString(String obj, String key) {
        String needle = "\"" + key + "\"";
        int k = obj.indexOf(needle);
        while (k >= 0) {
            int i = k + needle.length();
            while (i < obj.length() && (obj.charAt(i) == ' ' || obj.charAt(i) == ':')) i++;
            if (i < obj.length() && obj.charAt(i) == '"') return readJsonString(obj, i + 1);
            k = obj.indexOf(needle, k + needle.length());
        }
        return "";
    }

    private static long objNumber(String obj, String key) {
        String needle = "\"" + key + "\"";
        int k = obj.indexOf(needle);
        if (k < 0) return 0;
        int i = k + needle.length();
        while (i < obj.length() && (obj.charAt(i) == ' ' || obj.charAt(i) == ':')) i++;
        long v = 0;
        boolean any = false;
        while (i < obj.length() && obj.charAt(i) >= '0' && obj.charAt(i) <= '9') {
            v = v * 10 + (obj.charAt(i) - '0');
            any = true;
            i++;
        }
        return any ? v : 0;
    }

    private static String readJsonString(String s, int i) {
        StringBuilder sb = new StringBuilder();
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') break;
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'u' && i + 4 < s.length()) {
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    } catch (Exception e) { }
                    i += 4;
                } else if (n == 'n' || n == 't' || n == 'r') {
                    sb.append(' ');
                } else {
                    sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** The {...} object that contains position pos (balanced braces), or "". */
    private static String enclosingObject(String s, int pos) {
        int start = s.lastIndexOf('{', pos);
        int tries = 0;
        while (start >= 0 && tries++ < 6) {
            int end = matchBrace(s, start);
            if (end > pos) return s.substring(start, end + 1);
            start = s.lastIndexOf('{', start - 1);
        }
        return "";
    }

    private static int matchBrace(String s, int start) {
        int depth = 0;
        boolean inStr = false;
        int limit = Math.min(s.length(), start + 6000);
        for (int i = start; i < limit; i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') {
                inStr = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (--depth == 0) return i;
            }
        }
        return -1;
    }

    private static String metaContent(String html, String property) {
        int k = html.indexOf("property=\"" + property + "\"");
        if (k < 0) return "";
        int a = html.lastIndexOf('<', k);
        int b = html.indexOf('>', k);
        if (a < 0 || b < 0) return "";
        String tag = html.substring(a, b);
        int c = tag.indexOf("content=\"");
        if (c < 0) return "";
        int e = tag.indexOf('"', c + 9);
        if (e < 0) return "";
        return tag.substring(c + 9, e).replace("&amp;", "&").replace("&#x27;", "'")
                .replace("&quot;", "\"").replace("&#39;", "'");
    }

    private static String readSpotify(String link, List<String[]> out) throws IOException {
        String url = link;
        if (!url.contains("open.spotify.com")) {
            StringBuilder fin = new StringBuilder();
            fetchPage(url, fin);               // short link: follow redirects
            url = fin.toString();
        }
        String kind = url.contains("/album/") ? "album" : "playlist";
        int k = url.indexOf("/" + kind + "/");
        if (k < 0) throw new IOException("Only Spotify playlist and album links work");
        int s = k + kind.length() + 2;
        int e = s;
        while (e < url.length() && Character.isLetterOrDigit(url.charAt(e))) e++;
        String id = url.substring(s, e);
        if (id.isEmpty()) throw new IOException("Could not read the Spotify link");
        String html = fetchPage("https://open.spotify.com/embed/" + kind + "/" + id, null);
        HashSet<String> seen = new HashSet<>();
        int from = 0;
        while (out.size() < IMPORT_CAP) {
            int p = html.indexOf("spotify:track:", from);
            if (p < 0) break;
            from = p + 14;
            String obj = enclosingObject(html, p);
            if (obj.isEmpty()) continue;
            String uri = obj.substring(Math.max(0, obj.indexOf("spotify:track:")));
            int q = uri.indexOf('"');
            if (q > 0) uri = uri.substring(0, q);
            if (!seen.add(uri)) continue;
            String title = objString(obj, "title");
            if (title.isEmpty()) title = objString(obj, "name");
            String artist = objString(obj, "subtitle");
            if (title.isEmpty()) continue;
            long ms = objNumber(obj, "duration");
            if (ms <= 0) ms = objNumber(obj, "duration_ms");
            out.add(new String[]{title, artist.replace('\u00a0', ' '),
                    String.valueOf(ms > 1000 ? ms / 1000 : ms)});
        }
        String name = metaContent(html, "og:title");
        if (name.isEmpty()) name = objString(html, "name");
        return name.isEmpty() ? "Spotify import" : name;
    }

    private static int isoSeconds(String d) {
        // PT3M25S
        if (d == null || !d.startsWith("PT")) return 0;
        int total = 0, num = 0;
        for (int i = 2; i < d.length(); i++) {
            char c = d.charAt(i);
            if (c >= '0' && c <= '9') num = num * 10 + (c - '0');
            else {
                if (c == 'H') total += num * 3600;
                else if (c == 'M') total += num * 60;
                else if (c == 'S') total += num;
                num = 0;
            }
        }
        return total;
    }

    private static String readApple(String link, List<String[]> out) throws IOException {
        String html = fetchPage(link, null);
        HashSet<String> seen = new HashSet<>();
        // 1) schema.org data: MusicRecording entries.
        int from = 0;
        while (out.size() < IMPORT_CAP) {
            int p = html.indexOf("\"MusicRecording\"", from);
            if (p < 0) break;
            from = p + 16;
            String obj = enclosingObject(html, p);
            if (obj.isEmpty()) continue;
            String title = objString(obj, "name");
            if (title.isEmpty()) continue;
            String artist = "";
            int by = obj.indexOf("\"byArtist\"");
            if (by >= 0) artist = objString(obj.substring(by), "name");
            if (!seen.add(title + "|" + artist)) continue;
            out.add(new String[]{title, artist, String.valueOf(isoSeconds(objString(obj, "duration")))});
        }
        // 2) fallback: the page's own data (objects that hold a title and artistName).
        if (out.isEmpty()) {
            from = 0;
            while (out.size() < IMPORT_CAP) {
                int p = html.indexOf("\"artistName\"", from);
                if (p < 0) break;
                from = p + 12;
                String obj = enclosingObject(html, p);
                if (obj.isEmpty()) continue;
                String title = objString(obj, "title");
                String artist = objString(obj, "artistName");
                if (title.isEmpty() || artist.isEmpty()) continue;
                if (!seen.add(title + "|" + artist)) continue;
                long ms = objNumber(obj, "duration");
                out.add(new String[]{title, artist, String.valueOf(ms > 1000 ? ms / 1000 : 0)});
            }
        }
        String name = metaContent(html, "og:title");
        for (String cut : new String[]{" - Playlist by", " - Album by", " on Apple Music", " by "}) {
            int c = name.indexOf(cut);
            if (c > 0) {
                name = name.substring(0, c);
                break;
            }
        }
        return name.isEmpty() ? "Apple Music import" : name;
    }

    // ---- helpers ------------------------------------------------------------

    static String videoId(String url) {
        if (url == null) return "";
        int v = url.indexOf("v=");
        if (v < 0) return "";
        int end = url.indexOf('&', v);
        String id = end < 0 ? url.substring(v + 2) : url.substring(v + 2, end);
        return id.length() <= 15 ? id : "";
    }

    /** NewPipeExtractor needs the app to supply HTTP; plain HttpURLConnection. */
    private static final class Dl extends Downloader {
        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            final String url = request.url();
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setRequestMethod(request.httpMethod());
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setInstanceFollowRedirects(true);
                boolean hasUa = false;
                for (Map.Entry<String, List<String>> h : request.headers().entrySet()) {
                    String name = h.getKey();
                    // Let HttpURLConnection negotiate (and undo) compression itself.
                    if (name.equalsIgnoreCase("Accept-Encoding")) continue;
                    if (name.equalsIgnoreCase("User-Agent")) hasUa = true;
                    boolean first = true;
                    for (String value : h.getValue()) {
                        if (first) c.setRequestProperty(name, value);
                        else c.addRequestProperty(name, value);
                        first = false;
                    }
                }
                if (!hasUa) c.setRequestProperty("User-Agent", USER_AGENT);
                byte[] body = request.dataToSend();
                if (body != null && body.length > 0) {
                    c.setDoOutput(true);
                    try (OutputStream out = c.getOutputStream()) {
                        out.write(body);
                    }
                }
                int code = c.getResponseCode();
                if (code == 429) throw new ReCaptchaException("reCaptcha Challenge requested", url);
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String text = "";
                if (in != null) {
                    try (InputStream stream = in) {
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] chunk = new byte[16384];
                        int n;
                        while ((n = stream.read(chunk)) > 0) buf.write(chunk, 0, n);
                        text = new String(buf.toByteArray(), StandardCharsets.UTF_8);
                    }
                }
                Map<String, List<String>> headers = new HashMap<>();
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet())
                    if (e.getKey() != null) headers.put(e.getKey(), e.getValue());
                return new Response(code, c.getResponseMessage(), headers, text,
                        c.getURL().toString());
            } finally {
                c.disconnect();
            }
        }
    }
}
