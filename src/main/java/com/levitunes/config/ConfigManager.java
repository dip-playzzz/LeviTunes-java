package com.levitunes.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.levitunes.LeviTunesMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Persists the LeviTunes configuration in {@code <gameDir>/levitunes/config/config.json}.
 * Keys, defaults, clamping and the automatic temp-file + rename writes mirror
 * the v1.12.4 C++ ConfigManager so existing configs keep working.
 */
public final class ConfigManager {
    public static final int MAX_MUSIC_DIRECTORIES = 24;

    public static final class Config {
        public final List<String> musicDirectories = new ArrayList<>();
        public String selectedAudio = "";
        public int maxTracks = 1024;
        public int uiWidth = 2400;
        public int uiHeight = 1080;
        public int volumePercent = 80;
        public int uiOpacityPercent = 92;
        public int uiScalePercent = 100;
        public boolean autoResolutionScale = false;
        public int uiMode = 0;          // 0 follow system, 1 dark, 2 light
        public int loopMode = 0;        // 0 off, 1 all, 2 one
        public boolean shuffleEnabled = false;
        public boolean autoRadio = true;
        public boolean worldGlow = true;
        public int panelSize = 0;       // 0 compact, 1 large

        public int uiPanelX = 0;
        public int uiPanelY = 0;
        public boolean uiPanelPositionSaved = false;
        public int uiSortMode = 0;
        public int uiPage = 0;
        public int uiSourceOffset = 0;
        public String uiActivePlaylist = "";

        public boolean showFloatingButton = true;
        public int uiButtonX = 0;
        public int uiButtonY = 0;
        public boolean uiButtonPositionSaved = false;

        public boolean showLyricsOverlay = false;
        public int lyricsStyle = 0;     // 0 normal, 1 3D drum, 2 World
        public int uiStyle = 0;         // 0 Classic, 1 Glass, 2 Blur
        public String fontName = "";   // file name inside levitunes/fonts, empty = default
        public int worldColorMode = 0;  // 0 mint, 1 rainbow, 2 custom
        public int worldColorRgb = 0x52E3A4;
        public int uiLyricsX = 0;
        public int uiLyricsY = 0;
        public boolean uiLyricsPositionSaved = false;
    }

    private final Path modRoot;
    private final Path configDir;
    private final Path configPath;
    private final Path importDir;
    private final Path downloadsDir;
    private final Path thumbsDir;
    private final Path cacheDir;
    private final Config cfg = new Config();
    private long lastFileHash;
    private boolean loaded;

    public ConfigManager(Path gameDir) {
        this.modRoot = gameDir.toAbsolutePath().normalize().resolve("levitunes");
        this.configDir = modRoot.resolve("config");
        this.configPath = configDir.resolve("config.json");
        this.importDir = modRoot.resolve("music");
        this.downloadsDir = modRoot.resolve("downloads");
        this.thumbsDir = modRoot.resolve("thumbs");
        this.cacheDir = modRoot.resolve("cache");
    }

    public Path modRoot() { return modRoot; }
    public Path configDir() { return configDir; }
    public Path configPath() { return configPath; }
    public Path importDir() { return importDir; }
    public Path downloadsDir() { return downloadsDir; }
    public Path fontsDir() { return modRoot.resolve("fonts"); }
    public Path thumbsDir() { return thumbsDir; }
    public Path cacheDir() { return cacheDir; }
    public Path playlistsPath() { return modRoot.resolve("playlists.tsv"); }
    public Path logPath() { return modRoot.resolve("levitunes.log"); }
    public Config config() { return cfg; }

    public void initialize() {
        try {
            Files.createDirectories(configDir);
            Files.createDirectories(importDir);
            Files.createDirectories(fontsDir());
            Files.createDirectories(downloadsDir);
            Files.createDirectories(thumbsDir);
            Files.createDirectories(cacheDir.resolve("streams"));
        } catch (IOException e) {
            LeviTunesMod.LOGGER.warn("LeviTunes: cannot create mod folders under {}", modRoot, e);
        }
        load();
    }

    private void defaults() {
        cfg.musicDirectories.clear();
        cfg.selectedAudio = "";
        cfg.maxTracks = 1024;
        cfg.uiWidth = 2400;
        cfg.uiHeight = 1080;
        cfg.volumePercent = 80;
        cfg.uiOpacityPercent = 92;
        cfg.uiScalePercent = 100;
        cfg.autoResolutionScale = false;
        cfg.uiMode = 0;
        cfg.loopMode = 0;
        cfg.shuffleEnabled = false;
        cfg.autoRadio = true;
        cfg.worldGlow = true;
        cfg.panelSize = 0;
        cfg.uiPanelX = 0;
        cfg.uiPanelY = 0;
        cfg.uiPanelPositionSaved = false;
        cfg.uiSortMode = 0;
        cfg.uiPage = 0;
        cfg.uiSourceOffset = 0;
        cfg.uiActivePlaylist = "";
        cfg.showFloatingButton = true;
        cfg.uiButtonX = 0;
        cfg.uiButtonY = 0;
        cfg.uiButtonPositionSaved = false;
        cfg.showLyricsOverlay = false;
        cfg.lyricsStyle = 0;
        cfg.uiStyle = 0;
        cfg.fontName = "";
        cfg.worldColorMode = 0;
        cfg.worldColorRgb = 0x52E3A4;
        cfg.uiLyricsX = 0;
        cfg.uiLyricsY = 0;
        cfg.uiLyricsPositionSaved = false;

        // Songs imported in-game always live here and are always scanned.
        addMusicDirectory(importDir.toString());
        // Desktop equivalents of the Android Music / Download / Downloads folders.
        String home = System.getProperty("user.home", "");
        if (!home.isEmpty()) {
            Path h = Path.of(home);
            addMusicDirectory(h.resolve("Music").toString());
            addMusicDirectory(h.resolve("Download").toString());
            addMusicDirectory(h.resolve("Downloads").toString());
        }
    }

    private void addMusicDirectory(String value) {
        if (value == null) return;
        String v = value.trim();
        if (v.isEmpty() || cfg.musicDirectories.size() >= MAX_MUSIC_DIRECTORIES) return;
        for (String existing : cfg.musicDirectories)
            if (existing.equals(v)) return;
        cfg.musicDirectories.add(v);
    }

    public synchronized void load() {
        defaults();
        if (!Files.isRegularFile(configPath)) {
            writeConfig();
            loaded = true;
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(configPath);
            lastFileHash = hashBytes(bytes, bytes.length);
            String json = new String(bytes, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("music_directories") && root.get("music_directories").isJsonArray()) {
                JsonArray arr = root.getAsJsonArray("music_directories");
                for (JsonElement el : arr) {
                    if (el.isJsonPrimitive()) addMusicDirectory(el.getAsString());
                }
            }
            cfg.selectedAudio = str(root, "selected_audio", cfg.selectedAudio);
            cfg.maxTracks = clampInt(getInt(root, "max_tracks", cfg.maxTracks), 1, 1024);
            cfg.uiWidth = getInt(root, "ui_width", cfg.uiWidth);
            cfg.uiHeight = getInt(root, "ui_height", cfg.uiHeight);
            cfg.volumePercent = clampInt(getInt(root, "volume_percent", cfg.volumePercent), 0, 100);
            cfg.uiOpacityPercent = clampInt(getInt(root, "ui_opacity_percent", cfg.uiOpacityPercent), 20, 100);
            cfg.uiScalePercent = clampInt(getInt(root, "ui_scale_percent", cfg.uiScalePercent), 40, 150);
            cfg.autoResolutionScale = getBool(root, "auto_resolution_scale", false);
            cfg.uiMode = clampInt(getInt(root, "ui_mode", cfg.uiMode), 0, 2);
            cfg.loopMode = clampInt(getInt(root, "loop_mode", cfg.loopMode), 0, 2);
            cfg.shuffleEnabled = getBool(root, "shuffle_enabled", false);
            cfg.autoRadio = getBool(root, "auto_radio", true);
            cfg.worldGlow = getBool(root, "world_glow", true);
            cfg.panelSize = clampInt(getInt(root, "panel_size", 0), 0, 1);
            cfg.uiPanelX = Math.max(0, getInt(root, "ui_panel_x", 0));
            cfg.uiPanelY = Math.max(0, getInt(root, "ui_panel_y", 0));
            cfg.uiPanelPositionSaved = getBool(root, "ui_panel_position_saved", false);
            cfg.uiSortMode = clampInt(getInt(root, "ui_sort_mode", 0), 0, 2);
            cfg.uiPage = Math.max(0, getInt(root, "ui_page", 0));
            cfg.uiSourceOffset = Math.max(0, getInt(root, "ui_source_offset", 0));
            cfg.uiActivePlaylist = str(root, "ui_active_playlist", "");
            cfg.showFloatingButton = getBool(root, "show_floating_button", true);
            cfg.uiButtonX = Math.max(0, getInt(root, "ui_button_x", 0));
            cfg.uiButtonY = Math.max(0, getInt(root, "ui_button_y", 0));
            cfg.uiButtonPositionSaved = getBool(root, "ui_button_position_saved", false);
            cfg.showLyricsOverlay = getBool(root, "show_lyrics_overlay", false);
            cfg.lyricsStyle = clampInt(getInt(root, "lyrics_style", 0), 0, 2);
            int style = getInt(root, "ui_style", 0);
            if (style == 3) style = 2;      // the old "Dex" option is now Blur
            cfg.uiStyle = clampInt(style, 0, 2);
            cfg.fontName = str(root, "font_name", "");
            cfg.worldColorMode = clampInt(getInt(root, "world_color_mode", 0), 0, 2);
            Integer rgb = parseHexColor(str(root, "world_color", "#52E3A4"));
            if (rgb != null) cfg.worldColorRgb = rgb;
            cfg.uiLyricsX = Math.max(0, getInt(root, "ui_lyrics_x", 0));
            cfg.uiLyricsY = Math.max(0, getInt(root, "ui_lyrics_y", 0));
            cfg.uiLyricsPositionSaved = getBool(root, "ui_lyrics_position_saved", false);
        } catch (Exception e) {
            LeviTunesMod.LOGGER.warn("LeviTunes: config.json is unreadable, keeping defaults", e);
        }
        loaded = true;
    }

    private static int clampInt(int v, int lo, int hi) { return v < lo ? lo : Math.min(v, hi); }

    private static String str(JsonObject o, String key, String fallback) {
        try {
            if (o.has(key) && o.get(key).isJsonPrimitive()) return o.get(key).getAsString();
        } catch (Exception ignored) { }
        return fallback;
    }

    private static int getInt(JsonObject o, String key, int fallback) {
        try {
            if (o.has(key) && o.get(key).isJsonPrimitive()) return o.get(key).getAsInt();
        } catch (Exception ignored) { }
        return fallback;
    }

    private static boolean getBool(JsonObject o, String key, boolean fallback) {
        try {
            if (o.has(key) && o.get(key).isJsonPrimitive()) return o.get(key).getAsBoolean();
        } catch (Exception ignored) { }
        return fallback;
    }

    /** Accepts "#RRGGBB", "#AARRGGBB" or the same without '#'; keeps the RGB part. */
    public static Integer parseHexColor(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() != 6 && s.length() != 8) return null;
        try {
            long value = Long.parseLong(s, 16);
            return (int) (value & 0xFFFFFFL);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long hashBytes(byte[] data, int size) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < size; i++) {
            hash ^= (data[i] & 0xFFL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public synchronized void writeConfig() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n  \"music_directories\": [\n");
        for (int i = 0; i < cfg.musicDirectories.size(); i++) {
            sb.append("    \"").append(escape(cfg.musicDirectories.get(i))).append('"')
              .append(i + 1 == cfg.musicDirectories.size() ? "" : ",").append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"selected_audio\": \"").append(escape(cfg.selectedAudio)).append("\",\n");
        sb.append("  \"max_tracks\": ").append(cfg.maxTracks).append(",\n");
        sb.append("  \"ui_width\": ").append(cfg.uiWidth).append(",\n");
        sb.append("  \"ui_height\": ").append(cfg.uiHeight).append(",\n");
        sb.append("  \"volume_percent\": ").append(cfg.volumePercent).append(",\n");
        sb.append("  \"ui_opacity_percent\": ").append(cfg.uiOpacityPercent).append(",\n");
        sb.append("  \"ui_scale_percent\": ").append(cfg.uiScalePercent).append(",\n");
        sb.append("  \"auto_resolution_scale\": ").append(cfg.autoResolutionScale).append(",\n");
        sb.append("  \"ui_mode\": ").append(cfg.uiMode).append(",\n");
        sb.append("  \"loop_mode\": ").append(cfg.loopMode).append(",\n");
        sb.append("  \"shuffle_enabled\": ").append(cfg.shuffleEnabled).append(",\n");
        sb.append("  \"auto_radio\": ").append(cfg.autoRadio).append(",\n");
        sb.append("  \"world_glow\": ").append(cfg.worldGlow).append(",\n");
        sb.append("  \"panel_size\": ").append(cfg.panelSize).append(",\n");
        sb.append("  \"ui_panel_x\": ").append(cfg.uiPanelX).append(",\n");
        sb.append("  \"ui_panel_y\": ").append(cfg.uiPanelY).append(",\n");
        sb.append("  \"ui_panel_position_saved\": ").append(cfg.uiPanelPositionSaved).append(",\n");
        sb.append("  \"ui_sort_mode\": ").append(cfg.uiSortMode).append(",\n");
        sb.append("  \"ui_page\": ").append(cfg.uiPage).append(",\n");
        sb.append("  \"ui_source_offset\": ").append(cfg.uiSourceOffset).append(",\n");
        sb.append("  \"ui_active_playlist\": \"").append(escape(cfg.uiActivePlaylist)).append("\",\n");
        sb.append("  \"show_floating_button\": ").append(cfg.showFloatingButton).append(",\n");
        sb.append("  \"ui_button_x\": ").append(cfg.uiButtonX).append(",\n");
        sb.append("  \"ui_button_y\": ").append(cfg.uiButtonY).append(",\n");
        sb.append("  \"ui_button_position_saved\": ").append(cfg.uiButtonPositionSaved).append(",\n");
        sb.append("  \"show_lyrics_overlay\": ").append(cfg.showLyricsOverlay).append(",\n");
        sb.append("  \"lyrics_style\": ").append(cfg.lyricsStyle).append(",\n");
        sb.append("  \"ui_style\": ").append(cfg.uiStyle).append(",\n");
        sb.append("  \"font_name\": \"").append(escape(cfg.fontName)).append("\",\n");
        sb.append("  \"world_color_mode\": ").append(cfg.worldColorMode).append(",\n");
        sb.append("  \"world_color\": \"#").append(String.format("%06X", cfg.worldColorRgb & 0xFFFFFF)).append("\",\n");
        sb.append("  \"ui_lyrics_x\": ").append(cfg.uiLyricsX).append(",\n");
        sb.append("  \"ui_lyrics_y\": ").append(cfg.uiLyricsY).append(",\n");
        sb.append("  \"ui_lyrics_position_saved\": ").append(cfg.uiLyricsPositionSaved).append("\n}\n");
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        try {
            Path tmp = configPath.resolveSibling(configPath.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
            lastFileHash = hashBytes(bytes, bytes.length);
        } catch (IOException e) {
            LeviTunesMod.LOGGER.warn("LeviTunes: cannot write config {}", configPath, e);
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c >= 0x20) sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    /** Detects external edits of config.json (hot reload). Returns true when reloaded. */
    public synchronized boolean pollForExternalChange() {
        if (!Files.isRegularFile(configPath)) return false;
        try {
            byte[] bytes = Files.readAllBytes(configPath);
            long hash = hashBytes(bytes, bytes.length);
            if (hash == lastFileHash) return false;
            load();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public synchronized void saveSelected(String selectedPath) {
        cfg.selectedAudio = selectedPath == null ? "" : selectedPath;
        writeConfig();
    }

    public synchronized void setVolumePercent(int value) {
        cfg.volumePercent = clampInt(value, 0, 100);
        writeConfig();
    }

    public synchronized void setUiOpacityPercent(int value) {
        cfg.uiOpacityPercent = clampInt(value, 20, 100);
        writeConfig();
    }

    public synchronized void setUiScalePercent(int value) {
        cfg.uiScalePercent = clampInt(value, 40, 150);
        writeConfig();
    }

    public synchronized void setAutoResolutionScale(boolean enabled) {
        cfg.autoResolutionScale = enabled;
        writeConfig();
    }

    public synchronized void setUiMode(int value) {
        cfg.uiMode = clampInt(value, 0, 2);
        writeConfig();
    }

    public synchronized void setMaxTracks(int value) {
        cfg.maxTracks = clampInt(value, 1, 1024);
        writeConfig();
    }

    public synchronized void setLyricsStyle(int value) {
        cfg.lyricsStyle = clampInt(value, 0, 2);
        writeConfig();
    }

    public synchronized void setUiStyle(int value) {
        if (value == 3) value = 2;
        cfg.uiStyle = clampInt(value, 0, 2);
        writeConfig();
    }

    public synchronized void setWorldColorMode(int value) {
        cfg.worldColorMode = clampInt(value, 0, 2);
        writeConfig();
    }

    public synchronized void setWorldColor(String text) {
        Integer rgb = parseHexColor(text);
        if (rgb == null || rgb == cfg.worldColorRgb) return;
        cfg.worldColorRgb = rgb;
        writeConfig();
    }

    public synchronized void setLoopMode(int value) {
        cfg.loopMode = clampInt(value, 0, 2);
        writeConfig();
    }

    public synchronized void setShuffleEnabled(boolean enabled) {
        cfg.shuffleEnabled = enabled;
        writeConfig();
    }

    public synchronized void setAutoRadio(boolean enabled) {
        cfg.autoRadio = enabled;
        writeConfig();
    }

    public synchronized void setFontName(String name) {
        cfg.fontName = name == null ? "" : name;
        writeConfig();
    }

    public synchronized void setWorldGlow(boolean enabled) {
        cfg.worldGlow = enabled;
        writeConfig();
    }

    public synchronized void setPanelSize(int size) {
        cfg.panelSize = size == 1 ? 1 : 0;
        writeConfig();
    }

    public synchronized void setShowFloatingButton(boolean enabled) {
        cfg.showFloatingButton = enabled;
        writeConfig();
    }

    public synchronized void saveButtonPosition(int x, int y, boolean saved) {
        cfg.uiButtonX = Math.max(0, x);
        cfg.uiButtonY = Math.max(0, y);
        cfg.uiButtonPositionSaved = saved;
        writeConfig();
    }

    public synchronized void setShowLyricsOverlay(boolean enabled) {
        cfg.showLyricsOverlay = enabled;
        writeConfig();
    }

    public synchronized void saveLyricsPosition(int x, int y, boolean saved) {
        cfg.uiLyricsX = Math.max(0, x);
        cfg.uiLyricsY = Math.max(0, y);
        cfg.uiLyricsPositionSaved = saved;
        writeConfig();
    }

    public synchronized void savePanelUiState(int panelX, int panelY, boolean positionSaved,
                                              String activePlaylist, int sortMode, int page,
                                              int sourceOffset) {
        cfg.uiPanelX = Math.max(0, panelX);
        cfg.uiPanelY = Math.max(0, panelY);
        cfg.uiPanelPositionSaved = positionSaved;
        cfg.uiSortMode = clampInt(sortMode, 0, 2);
        cfg.uiPage = Math.max(0, page);
        cfg.uiSourceOffset = Math.max(0, sourceOffset);
        cfg.uiActivePlaylist = activePlaylist == null ? "" : activePlaylist;
        writeConfig();
    }

    public synchronized void flushAutoSave() {
        writeConfig();
    }

    public synchronized void reloadFromDisk() {
        load();
    }
}
