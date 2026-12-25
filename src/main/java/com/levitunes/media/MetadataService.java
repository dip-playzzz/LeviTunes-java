package com.levitunes.media;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.audio.AudioHeader;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.datatype.Artwork;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads tags, duration and embedded / sidecar cover art with jaudiotagger.
 * Every call is defensive: a broken tag must never break library scanning.
 */
public final class MetadataService {
    public static final class Meta {
        public String title = "";
        public String artist = "";
        public String album = "";
        public long durationMs;
        public byte[] artwork;
    }

    private static final String[] ART_NAMES = {
            "cover.jpg", "cover.jpeg", "cover.png",
            "folder.jpg", "folder.jpeg", "folder.png",
            "front.jpg", "front.jpeg", "front.png"
    };

    private MetadataService() { }

    public static Meta read(Path file) {
        Meta meta = new Meta();
        if (file == null || !Files.isRegularFile(file)) return meta;
        try {
            AudioFile af = AudioFileIO.read(file.toFile());
            if (af != null) {
                AudioHeader header = af.getAudioHeader();
                if (header != null) {
                    try {
                        meta.durationMs = Math.max(0, header.getTrackLength()) * 1000L;
                    } catch (Throwable ignored) { }
                }
                Tag tag = af.getTag();
                if (tag != null) {
                    meta.title = clean(first(tag, FieldKey.TITLE), 160);
                    meta.artist = clean(first(tag, FieldKey.ARTIST), 100);
                    if (meta.artist.isEmpty())
                        meta.artist = clean(first(tag, FieldKey.ALBUM_ARTIST), 100);
                    meta.album = clean(first(tag, FieldKey.ALBUM), 120);
                    meta.artwork = artworkFromTag(tag);
                }
            }
        } catch (Throwable ignored) {
            // Unsupported/corrupt tags: fall back to sidecar/folder art below.
        }
        if (meta.artwork == null || meta.artwork.length == 0)
            meta.artwork = readExternalArt(file);
        return meta;
    }

    private static String first(Tag tag, FieldKey key) {
        try {
            String v = tag.getFirst(key);
            return v == null ? "" : v.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(s.length(), max));
        for (int i = 0; i < s.length() && sb.length() < max; i++) {
            char c = s.charAt(i);
            if (c < 0x20 || (c >= 0xD800 && c <= 0xDFFF)) continue;
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private static byte[] artworkFromTag(Tag tag) {
        try {
            List<Artwork> list = tag.getArtworkList();
            if (list == null) return null;
            for (Artwork art : list) {
                if (art == null) continue;
                try {
                    if (art.isLinked()) continue;
                    byte[] data = art.getBinaryData();
                    if (data != null && data.length > 64 && data.length < 8_000_000) return data;
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static byte[] readExternalArt(Path file) {
        try {
            String name = file.getFileName().toString();
            int dot = name.lastIndexOf('.');
            String stem = dot > 0 ? name.substring(0, dot) : name;
            Path dir = file.toAbsolutePath().getParent();
            if (dir == null) return null;
            String[] sidecars = {stem + ".jpg", stem + ".jpeg", stem + ".png"};
            for (String s : sidecars) {
                byte[] b = readSmall(dir.resolve(s));
                if (b != null) return b;
            }
            for (String s : ART_NAMES) {
                byte[] b = readSmall(dir.resolve(s));
                if (b != null) return b;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static byte[] readSmall(Path p) {
        try {
            if (!Files.isRegularFile(p)) return null;
            long size = Files.size(p);
            if (size <= 64 || size > 6_000_000) return null;
            return Files.readAllBytes(p);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Reads only the sidecar/folder art (used for downloaded tracks). */
    public static byte[] sidecarArt(Path file) {
        return readExternalArt(file);
    }

    public static boolean looksLikeImage(Path file, byte[] bytes) {
        if (bytes == null || bytes.length < 4) return false;
        return true;
    }

    static byte[] readStream(InputStream in) {
        try (in) {
            return in.readAllBytes();
        } catch (Exception e) {
            return null;
        }
    }
}
