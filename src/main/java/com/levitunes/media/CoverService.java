package com.levitunes.media;

import com.levitunes.config.ConfigManager;
import com.levitunes.library.MusicTrack;
import com.levitunes.util.TextUtil;

import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous cover-art and tag loader. Worker threads read tags / download
 * thumbnails; texture registration and track updates happen on the client
 * thread inside {@link #poll()}.
 */
public final class CoverService {
    private static final int MAX_ENTRIES = 160;
    private static final long MAX_IMAGE_BYTES = 3_000_000L;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";

    public static final class CoverInfo {
        public volatile Identifier texture;
        public volatile int accent = 0x52E3A4;
        public volatile int textureWidth = 1;
        public volatile int textureHeight = 1;
        public volatile boolean ready;
    }

    private static final class Entry {
        final String key;
        final CoverInfo info = new CoverInfo();
        final MusicTrack track;         // non-null for local tracks
        volatile int state;             // 0 loading, 1 bytes pending, 2 ready, 3 failed
        volatile byte[] bytes;
        volatile String metaTitle = "";
        volatile String metaArtist = "";
        volatile long metaDurationMs;
        volatile boolean metaApplied;
        boolean decoding;

        Entry(String key, MusicTrack track) {
            this.key = key;
            this.track = track;
        }
    }

    private final ConfigManager config;
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "LeviTunes-covers");
        t.setDaemon(true);
        return t;
    });
    private final LinkedHashMap<String, Entry> entries =
            new LinkedHashMap<>(64, 0.75f, true);
    private int textureCounter;

    public CoverService(ConfigManager config) {
        this.config = config;
    }

    /** Cover for a local library track; starts a tag/art read on first request. */
    public CoverInfo localCover(MusicTrack track) {
        if (track == null || track.path == null || track.path.isEmpty()) return null;
        String key = "L:" + track.path;
        Entry e;
        synchronized (this) {
            e = entries.get(key);
            if (e == null) {
                e = new Entry(key, track);
                entries.put(key, e);
                submitLocal(e);
            }
        }
        return e.info;
    }

    /** Cover for an online item identified by video id / thumbnail URL. */
    public CoverInfo thumbCover(String videoId, String thumbUrl) {
        String url = thumbUrl == null ? "" : thumbUrl.trim();
        if (url.isEmpty() && videoId != null && videoId.length() == 11) {
            url = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
        }
        if (url.isEmpty()) return null;
        if (url.startsWith("//")) url = "https:" + url;
        String key = "T:" + url;
        Entry e;
        synchronized (this) {
            e = entries.get(key);
            if (e == null) {
                e = new Entry(key, null);
                entries.put(key, e);
                submitThumb(e, url);
            }
        }
        return e.info;
    }

    /** Accent computed for a track's art, or -1 when not loaded yet. */
    public synchronized int accentFor(String key) {
        Entry e = entries.get(key);
        return e != null && e.info.ready ? e.info.accent : -1;
    }

    private void submitLocal(Entry e) {
        pool.execute(() -> {
            try {
                MetadataService.Meta meta = MetadataService.read(Path.of(e.track.path));
                e.metaTitle = meta.title == null ? "" : meta.title;
                e.metaArtist = meta.artist == null ? "" : meta.artist;
                e.metaDurationMs = meta.durationMs;
                if (meta.artwork != null && meta.artwork.length > 0) {
                    e.bytes = meta.artwork;
                    e.state = 1;
                } else {
                    e.state = 3;
                }
            } catch (Throwable t) {
                e.state = 3;
            }
        });
    }

    private void submitThumb(Entry e, String url) {
        pool.execute(() -> {
            try {
                byte[] bytes = loadThumb(url);
                if (bytes != null && bytes.length > 0) {
                    e.bytes = bytes;
                    e.state = 1;
                } else {
                    e.state = 3;
                }
            } catch (Throwable t) {
                e.state = 3;
            }
        });
    }

    private byte[] loadThumb(String url) throws Exception {
        String name = Integer.toHexString(url.hashCode()) + "_" + Integer.toHexString(url.length()) + ".img";
        Path cached = config.thumbsDir().resolve(name);
        if (Files.isRegularFile(cached)) {
            try {
                long size = Files.size(cached);
                if (size > 64 && size < MAX_IMAGE_BYTES) return Files.readAllBytes(cached);
            } catch (Throwable ignored) { }
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", USER_AGENT);
            int code = c.getResponseCode();
            if (code != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_IMAGE_BYTES) return null;
                }
            }
            byte[] data = out.toByteArray();
            if (data.length > 64) {
                try {
                    Files.createDirectories(cached.getParent());
                    Path tmp = cached.resolveSibling(name + ".tmp");
                    Files.write(tmp, data);
                    try {
                        Files.move(tmp, cached, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (Exception atomicFailed) {
                        Files.move(tmp, cached, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Throwable ignored) { }
            }
            return data;
        } finally {
            c.disconnect();
        }
    }

    /** Call on the client thread (tick / render). Applies metadata and uploads art. */
    public void poll() {
        List<Entry> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(entries.values());
        }
        int decodedThisPoll = 0;
        for (Entry e : snapshot) {
            if (e.track != null && !e.metaApplied && (e.metaTitle != null || e.metaArtist != null)) {
                boolean loaded = e.state == 1 || e.state == 2 || e.state == 3;
                if (loaded) {
                    e.metaApplied = true;
                    if (!e.metaTitle.isEmpty()) e.track.title = e.metaTitle;
                    if (!e.metaArtist.isEmpty()) e.track.artist = e.metaArtist;
                    if (e.metaDurationMs > 0) e.track.durationMs = e.metaDurationMs;
                    if (e.state != 1 && e.state != 2) e.track.metadataState = 1;
                }
            }
            if (e.state == 1 && !e.decoding && decodedThisPoll < 3) {
                e.decoding = true;
                byte[] bytes = e.bytes;
                e.bytes = null;
                decodedThisPoll++;
                try {
                    NativeImage image = NativeImage.read(bytes);
                    int imgW = Math.max(1, image.getWidth());
                    int imgH = Math.max(1, image.getHeight());
                    int accent = computeAccent(image);
                    Minecraft mc = Minecraft.getInstance();
                    Identifier id = null;
                    if (mc != null && mc.getTextureManager() != null) {
                        textureCounter++;
                        String texName = "cover_" + textureCounter;
                        id = Identifier.fromNamespaceAndPath("levitunes", texName);
                        mc.getTextureManager().register(id, new DynamicTexture(() -> "levitunes " + texName, image));
                    }
                    if (id != null) {
                        e.info.texture = id;
                        e.info.accent = accent;
                        e.info.textureWidth = imgW;
                        e.info.textureHeight = imgH;
                        e.info.ready = true;
                        e.state = 2;
                        if (e.track != null) e.track.metadataState = 2;
                    } else {
                        e.state = 3;
                    }
                } catch (Throwable t) {
                    e.state = 3;
                    if (e.track != null) e.track.metadataState = 1;
                } finally {
                    e.decoding = false;
                }
            }
        }
        evictIfNeeded();
    }

    private void evictIfNeeded() {
        List<Entry> toDestroy = new ArrayList<>();
        synchronized (this) {
            if (entries.size() <= MAX_ENTRIES) return;
            Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
            while (it.hasNext() && entries.size() > MAX_ENTRIES - 24) {
                Entry e = it.next().getValue();
                if (e.state == 0 || e.state == 1) continue;   // still loading
                it.remove();
                if (e.info.ready && e.info.texture != null) toDestroy.add(e);
            }
        }
        if (!toDestroy.isEmpty()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) {
                for (Entry e : toDestroy) {
                    try { mc.getTextureManager().release(e.info.texture); } catch (Throwable ignored) { }
                }
            }
        }
    }

    /** Average of reasonably bright/saturated pixels, rotated slightly toward mint. */
    private static int computeAccent(NativeImage image) {
        try {
            int w = image.getWidth(), h = image.getHeight();
            if (w <= 0 || h <= 0) return 0x52E3A4;
            int stepX = Math.max(1, w / 24), stepY = Math.max(1, h / 24);
            long rs = 0, gs = 0, bs = 0, weight = 0;
            for (int y = 0; y < h; y += stepY) {
                for (int x = 0; x < w; x += stepX) {
                    int c = image.getPixel(x, y);   // ARGB in 1.21.11
                    int a = (c >>> 24) & 0xFF;
                    if (a < 96) continue;
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    int max = Math.max(r, Math.max(g, b));
                    int min = Math.min(r, Math.min(g, b));
                    if (max < 30) continue;
                    int sat = max - min;
                    int wgt = 16 + sat * 2 + max / 8;
                    rs += (long) r * wgt;
                    gs += (long) g * wgt;
                    bs += (long) b * wgt;
                    weight += wgt;
                }
            }
            if (weight == 0) return 0x52E3A4;
            int r = (int) (rs / weight);
            int g = (int) (gs / weight);
            int b = (int) (bs / weight);
            // Brighten very dark accents so white text stays readable on top.
            int lum = (r * 3 + g * 6 + b) / 10;
            if (lum < 72) {
                int boost = 72 - lum;
                r = Math.min(255, r + boost);
                g = Math.min(255, g + boost);
                b = Math.min(255, b + boost);
            }
            return (r << 16) | (g << 8) | b;
        } catch (Throwable t) {
            return 0x52E3A4;
        }
    }

    public void shutdown() {
        pool.shutdownNow();
    }
}
