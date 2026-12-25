package com.levitunes.library;

import com.levitunes.config.ConfigManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * Folder scanner and in-memory library, ported from the v1.12.4 MusicLibrary:
 * hidden files are skipped, recursive folders up to depth 8 each become a
 * source when they directly hold audio, a configured audio file becomes its
 * parent's source, and {@code downloads/} is always scanned.
 */
public final class MusicLibrary {
    public static final int MAX_TRACKS = 1024;
    public static final int MAX_SOURCES = 96;
    private static final long SCAN_TIME_LIMIT_MS = 20_000L;

    private static final String[] AUDIO_EXTENSIONS = {
            ".mp3", ".mp2", ".mp1", ".mpa", ".m4a", ".m4b", ".m4r",
            ".aac", ".adts", ".ogg", ".oga", ".opus", ".spx",
            ".wav", ".wave", ".bwf", ".flac", ".alac", ".ape", ".mac",
            ".wv", ".tta", ".tak", ".aif", ".aiff", ".aifc", ".caf",
            ".au", ".snd", ".amr", ".awb", ".ac3", ".ec3", ".eac3",
            ".dts", ".dtshd", ".wma", ".ra", ".aa", ".aax", ".voc",
            ".gsm", ".mid", ".midi", ".kar", ".xmf", ".mxmf", ".rtttl",
            ".rtx", ".ota", ".imy", ".mka"
    };

    private final List<MusicTrack> tracks = new ArrayList<>();
    private final List<MusicSource> sources = new ArrayList<>();
    private String downloadsDir = "";
    private long deadlineMs;
    private BooleanSupplier abortFlag;

    public static boolean isAudioPath(String path) {
        if (path == null || path.isEmpty()) return false;
        String lower = path.toLowerCase(Locale.ROOT);
        for (String ext : AUDIO_EXTENSIONS)
            if (lower.endsWith(ext)) return true;
        return false;
    }

    public void setDownloadsDir(String dir) {
        this.downloadsDir = dir == null ? "" : dir;
    }

    public synchronized int count() { return tracks.size(); }
    public synchronized int sourceCount() { return sources.size(); }

    public synchronized MusicTrack track(int index) {
        return index >= 0 && index < tracks.size() ? tracks.get(index) : null;
    }

    public synchronized MusicSource source(int index) {
        return index >= 0 && index < sources.size() ? sources.get(index) : null;
    }

    public synchronized List<MusicTrack> snapshotTracks() { return new ArrayList<>(tracks); }
    public synchronized List<MusicSource> snapshotSources() { return new ArrayList<>(sources); }

    public synchronized int filteredCount(int sourceIndex) {
        if (sourceIndex < 0) return tracks.size();
        int n = 0;
        for (MusicTrack t : tracks) if (t.sourceIndex == sourceIndex) n++;
        return n;
    }

    public synchronized int filteredGlobalIndex(int sourceIndex, int filteredIndex) {
        if (filteredIndex < 0) return -1;
        if (sourceIndex < 0) return filteredIndex < tracks.size() ? filteredIndex : -1;
        int cursor = 0;
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).sourceIndex != sourceIndex) continue;
            if (cursor++ == filteredIndex) return i;
        }
        return -1;
    }

    public synchronized int filteredIndexOfGlobal(int sourceIndex, int globalIndex) {
        if (globalIndex < 0 || globalIndex >= tracks.size()) return -1;
        if (sourceIndex < 0) return globalIndex;
        int cursor = 0;
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).sourceIndex != sourceIndex) continue;
            if (i == globalIndex) return cursor;
            cursor++;
        }
        return -1;
    }

    public synchronized int globalIndexForPath(String path) {
        if (path == null || path.isEmpty()) return -1;
        for (int i = 0; i < tracks.size(); i++)
            if (tracks.get(i).path.equals(path)) return i;
        return -1;
    }

    public synchronized int sourceIndexForPath(String path) {
        if (path == null || path.isEmpty()) return -1;
        for (int i = 0; i < sources.size(); i++)
            if (sources.get(i).path.equals(path)) return i;
        return -1;
    }

    private static final class ScanResult {
        final List<MusicTrack> tracks = new ArrayList<>();
        final List<MusicSource> sources = new ArrayList<>();
    }

    /** Scans everything on the calling thread and swaps the library atomically. */
    public void scan(ConfigManager.Config config, BooleanSupplier abort) {
        ScanResult result = new ScanResult();
        this.abortFlag = abort;
        this.deadlineMs = System.currentTimeMillis() + SCAN_TIME_LIMIT_MS;
        for (int i = 0; i < config.musicDirectories.size(); i++) {
            scanConfiguredPath(result, config.musicDirectories.get(i), config);
            if (result.tracks.size() >= config.maxTracks || result.tracks.size() >= MAX_TRACKS) break;
        }
        if (!downloadsDir.isEmpty() && result.tracks.size() < MAX_TRACKS)
            scanDirectory(result, downloadsDir, config, 0, true);
        removeEmptySources(result);
        synchronized (this) {
            tracks.clear();
            tracks.addAll(result.tracks);
            sources.clear();
            sources.addAll(result.sources);
        }
        this.abortFlag = null;
    }

    private boolean scanShouldStop() {
        if (abortFlag != null && abortFlag.getAsBoolean()) return true;
        return deadlineMs != 0 && System.currentTimeMillis() > deadlineMs;
    }

    private static String normalizeDirectoryPath(String raw) {
        if (raw == null) return "";
        String p = raw;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    private static String fileNameOf(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String parentDirectoryOf(String path) {
        String norm = normalizeDirectoryPath(path);
        int slash = norm.lastIndexOf('/');
        if (slash < 0) return ".";
        if (slash == 0) return "/";
        return norm.substring(0, slash);
    }

    private static int addSource(ScanResult r, String rawPath, boolean configured) {
        if (rawPath == null || rawPath.isEmpty() || r.sources.size() >= MAX_SOURCES) return -1;
        String path = normalizeDirectoryPath(rawPath);
        for (int i = 0; i < r.sources.size(); i++) {
            if (r.sources.get(i).path.equals(path)) {
                if (configured) r.sources.get(i).configured = true;
                return i;
            }
        }
        MusicSource source = new MusicSource();
        source.path = path;
        source.configured = configured;
        String base = fileNameOf(path);
        String baseLabel = base.isEmpty() ? "Audio" : base;
        source.label = baseLabel.length() > 63 ? baseLabel.substring(0, 63) : baseLabel;
        int duplicateNumber = 2;
        boolean unique = false;
        while (!unique) {
            unique = true;
            for (int i = 0; i < r.sources.size(); i++) {
                if (r.sources.get(i).label.equalsIgnoreCase(source.label)) {
                    unique = false;
                    String suffix = " (" + (duplicateNumber++) + ")";
                    int room = 64 - suffix.length();
                    String stem = baseLabel.length() > room ? baseLabel.substring(0, Math.max(0, room)) : baseLabel;
                    source.label = stem + suffix;
                    break;
                }
            }
        }
        r.sources.add(source);
        return r.sources.size() - 1;
    }

    /** Downloaded songs keep their tags in a sidecar {@code <id>.info}: title\nartist\nseconds. */
    private static void readDownloadInfo(String audioPath, MusicTrack track) {
        String infoPath = stripExtension(audioPath) + ".info";
        try {
            if (!Files.isRegularFile(Paths.get(infoPath))) return;
            List<String> lines = Files.readAllLines(Paths.get(infoPath), StandardCharsets.UTF_8);
            if (lines.isEmpty()) return;
            if (!lines.get(0).isEmpty()) track.title = cap(lines.get(0).trim(), 255);
            if (lines.size() > 1 && !lines.get(1).isEmpty()) track.artist = cap(lines.get(1).trim(), 159);
        } catch (Exception ignored) {
            // sidecar unreadable: the fallback title/artist stay
        }
    }

    private static String stripExtension(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(0, dot) : path;
    }

    private static String cap(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private boolean inDownloads(String path) {
        return !downloadsDir.isEmpty() && path.startsWith(downloadsDir);
    }

    private void addTrack(ScanResult r, String path, int sourceIndex) {
        if (path == null || path.isEmpty() || r.tracks.size() >= MAX_TRACKS) return;
        for (MusicTrack existing : r.tracks)
            if (existing.path.equals(path)) return;

        MusicTrack track = new MusicTrack();
        track.path = cap(path, 511);
        track.name = cap(fileNameOf(path), 255);
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot > slash + 1 && dot + 1 < path.length()) {
            track.format = cap(path.substring(dot + 1).toUpperCase(Locale.ROOT), 11);
            track.title = cap(path.substring(slash + 1, dot), 255);
        } else {
            track.format = "AUDIO";
            track.title = track.name;
        }
        if (inDownloads(path)) readDownloadInfo(path, track);
        track.sourceIndex = sourceIndex;
        track.metadataState = 0;
        r.tracks.add(track);
        if (sourceIndex >= 0 && sourceIndex < r.sources.size())
            r.sources.get(sourceIndex).trackCount++;
    }

    private void scanDirectory(ScanResult r, String rawPath, ConfigManager.Config config,
                               int depth, boolean configuredRoot) {
        if (rawPath == null || rawPath.isEmpty() || depth > 8 || scanShouldStop() ||
            r.tracks.size() >= config.maxTracks || r.tracks.size() >= MAX_TRACKS) return;
        Path dir;
        try {
            dir = Paths.get(rawPath);
            if (!Files.isDirectory(dir)) return;
        } catch (Exception e) {
            return;
        }

        // The folder becomes a playlist only when it directly contains audio.
        int sourceIndex = -1;
        try (DirectoryStream<Path> direct = Files.newDirectoryStream(dir)) {
            for (Path child : direct) {
                if (scanShouldStop()) break;
                String name = child.getFileName().toString();
                if (name.startsWith(".")) continue;
                if (!Files.isDirectory(child) && isAudioPath(child.toString())) {
                    sourceIndex = addSource(r, rawPath, configuredRoot);
                    break;
                }
            }
        } catch (Exception ignored) {
            return;
        }

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                if (r.tracks.size() >= config.maxTracks || r.tracks.size() >= MAX_TRACKS) break;
                if (scanShouldStop()) break;
                String name = child.getFileName().toString();
                if (name.startsWith(".")) continue;
                String childPath = child.toString();
                if (Files.isDirectory(child)) {
                    scanDirectory(r, childPath, config, depth + 1, false);
                } else if (isAudioPath(childPath)) {
                    if (sourceIndex < 0) sourceIndex = addSource(r, rawPath, configuredRoot);
                    addTrack(r, childPath, sourceIndex);
                }
            }
        } catch (Exception ignored) {
            // unreadable folder: keep whatever was already collected
        }
    }

    private void scanConfiguredPath(ScanResult r, String rawPath, ConfigManager.Config config) {
        if (rawPath == null || rawPath.isEmpty() ||
            r.tracks.size() >= config.maxTracks || r.tracks.size() >= MAX_TRACKS) return;
        String path = rawPath.trim();
        if (path.isEmpty()) return;
        if (isAudioPath(path)) {
            String parent = parentDirectoryOf(path);
            int sourceIndex = addSource(r, parent, true);
            addTrack(r, path, sourceIndex);
            return;
        }
        scanDirectory(r, path, config, 0, true);
    }

    private static void removeEmptySources(ScanResult r) {
        int[] remap = new int[MAX_SOURCES];
        java.util.Arrays.fill(remap, -1);
        int write = 0;
        for (int read = 0; read < r.sources.size(); read++) {
            if (r.sources.get(read).trackCount <= 0) continue;
            remap[read] = write;
            if (write != read) r.sources.set(write, r.sources.get(read));
            write++;
        }
        while (r.sources.size() > write) r.sources.remove(r.sources.size() - 1);
        for (MusicTrack t : r.tracks) {
            int old = t.sourceIndex;
            t.sourceIndex = old >= 0 && old < MAX_SOURCES ? remap[old] : -1;
        }
    }
}
