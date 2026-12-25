package com.levitunes.core;

import com.levitunes.audio.AudioEngine;
import com.levitunes.config.ConfigManager;
import com.levitunes.library.MusicLibrary;
import com.levitunes.library.MusicSource;
import com.levitunes.library.MusicTrack;
import com.levitunes.library.PlaylistStore;
import com.levitunes.lyrics.LyricsService;
import com.levitunes.media.CoverService;
import com.levitunes.online.YtItem;
import com.levitunes.online.YtService;
import com.levitunes.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application state machine ported from v1.12.4 NativeMusicUi.cpp: local
 * library browsing, online search/lists/playlists, play queue, auto radio,
 * offline downloads, Spotify/Apple import, synced lyrics and row menus.
 * All public methods and {@link #tick()} run on the Minecraft client thread;
 * blocking work is offloaded to a small daemon pool and posted back.
 */
public final class LeviTunesController {
    public static final int KIND_SONG = 0;
    public static final int KIND_ALBUM = 1;
    public static final int KIND_YT_LIST = 2;
    public static final int KIND_PLAYLIST_ROW = 4;
    public static final int KIND_LOCAL = 5;

    public static final int VIEW_SEARCH = 0;
    public static final int VIEW_LIST = 1;
    public static final int VIEW_PLAYLISTS = 2;

    public static final int STATE_IDLE = 0;
    public static final int STATE_BUSY = 1;
    public static final int STATE_DONE = 2;
    public static final int STATE_FAILED = 3;

    public static final int QUEUE_CAP = 64;
    public static final int VISIBLE_SOURCES = 7;
    public static final int MAX_DOWNLOAD_QUEUE = 8;

    // Menu actions (identical to v1.12.4 MenuAction).
    public static final int MA_FAV = 1, MA_CHOOSE = 2, MA_ARTIST = 3, MA_REMOVE_FROM_LIST = 4,
            MA_OPEN = 5, MA_SAVE_LIVE = 6, MA_RENAME = 7, MA_DELETE = 8, MA_ADD_TO = 9,
            MA_NEW_PLAYLIST = 10, MA_MORE = 11, MA_DOWNLOAD = 12, MA_DELETE_DOWNLOAD = 13,
            MA_PLAY_NEXT = 14, MA_ADD_QUEUE = 15, MA_VIEW_QUEUE = 16, MA_REMOVE_QUEUE = 17,
            MA_COPY_LIST = 18;

    public static final class MenuEntry {
        public String label;
        public int action;
        public int arg;

        MenuEntry(String label, int action, int arg) {
            this.label = label;
            this.action = action;
            this.arg = arg;
        }
    }

    private final ConfigManager config;
    private final MusicLibrary library;
    private final PlaylistStore store;
    private final AudioEngine engine;
    private final CoverService covers;

    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "LeviTunes-worker");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentLinkedQueue<Runnable> mainTasks = new ConcurrentLinkedQueue<>();

    // ---- local library view ----
    public int activeTab;
    public int sortMode;
    public int page;
    public int sourceOffset;
    public String searchText = "";
    public boolean searchActive;
    public boolean scanning;

    // ---- online view ----
    public boolean online;
    public int onlineFilter;           // 0 songs, 1 albums, 2 playlists/lists
    public int onlineView = VIEW_SEARCH;
    public final List<YtItem> onlineItems = new ArrayList<>();
    public int onlineState = STATE_IDLE;
    public String onlineStatus = "";
    public int listSource = -1;        // -1 search, -3 queue, >= 0 stored list
    public String listTitle = "";
    public boolean listBusy;
    public String listStatus = "";

    // ---- queue / radio ----
    public final List<YtItem> queue = new ArrayList<>();
    public YtItem onlinePlay = new YtItem();
    public boolean radioMode;
    private boolean radioPending;
    private long radioSerial;
    private long startSerial;
    private final String[] radioRecent = new String[32];
    private int radioRecentPos;

    // ---- playback context ----
    private int playbackSourceFilter = -1;
    private String playbackSourcePath = "";
    private boolean listContext;
    private long lastCompletionSerial;
    private String lastHandledErrorKey = "";
    private long onlineOp;
    private long listOp;
    private int volumeBeforeMute = 80;

    // ---- lyrics ----
    public boolean showLyrics;
    public final List<LyricsService.Line> lyrics = new ArrayList<>();
    public int lyricsState = STATE_IDLE;
    public String lyricsMessage = "";
    private String lyricsKey = "";
    private long lyricsOp;

    // ---- toast ----
    public String toastText = "";
    public long toastUntilMs;
    public long toastSerial;

    // ---- menu ----
    public boolean menuOpen;
    public int menuMode;               // 0 row menu, 1 add-to-playlist
    public int menuPage;
    public int menuRow;
    public YtItem menuItem;
    public final List<MenuEntry> menuEntries = new ArrayList<>();
    private int deleteConfirmIndex = -1;

    // ---- downloads ----
    public final List<YtItem> downloadQueue = new ArrayList<>();
    public YtItem downloadCurrent;
    public boolean downloadActive;
    public volatile int downloadPercent;

    // ---- import ----
    public boolean importActive;
    public volatile String importStatusText = "";

    // back state for leaving a list
    private int backView = VIEW_SEARCH;
    private final List<YtItem> backItems = new ArrayList<>();
    private String backTitle = "";
    private int backListSource = -1;

    public LeviTunesController(ConfigManager config, MusicLibrary library,
                               PlaylistStore store, AudioEngine engine, CoverService covers) {
        this.config = config;
        this.library = library;
        this.store = store;
        this.engine = engine;
        this.covers = covers;
    }

    public ConfigManager config() { return config; }
    public MusicLibrary library() { return library; }
    public PlaylistStore store() { return store; }
    public AudioEngine engine() { return engine; }
    public CoverService covers() { return covers; }

    public void start() {
        restorePanelUiState();
        engine.setVolumePercent(config.config().volumePercent);
        lastCompletionSerial = engine.snapshot().completionSerial;
        rescan();
    }

    public void shutdown() {
        engine.shutdown();
        covers.shutdown();
        pool.shutdownNow();
    }

    private void post(Runnable r) { mainTasks.add(r); }

    // ---- config / panel UI state ------------------------------------------

    public void restorePanelUiState() {
        ConfigManager.Config c = config.config();
        sortMode = TextUtil.clampInt(c.uiSortMode, 0, 2);
        page = Math.max(0, c.uiPage);
        sourceOffset = Math.max(0, c.uiSourceOffset);
        activeTab = 0;
        if (!c.uiActivePlaylist.isEmpty()) {
            for (int i = 0; i < library.sourceCount(); i++) {
                MusicSource s = library.source(i);
                if (s != null && s.path.equals(c.uiActivePlaylist)) {
                    activeTab = i + 1;
                    break;
                }
            }
        }
        ensureSourceVisible();
    }

    public void savePanelUiState(int panelX, int panelY, boolean positionSaved) {
        String activePath = "";
        if (activeTab > 0) {
            MusicSource s = library.source(activeTab - 1);
            if (s != null) activePath = s.path;
        }
        config.savePanelUiState(panelX, panelY, positionSaved, activePath,
                sortMode, page, sourceOffset);
    }

    public void ensureSourceVisible() {
        int total = library.sourceCount() + 1;
        if (activeTab < 0) activeTab = 0;
        if (activeTab >= total) activeTab = total - 1;
        int activeSource = activeTab - 1;
        if (activeSource >= 0) {
            if (activeSource < sourceOffset) sourceOffset = activeSource;
            if (activeSource >= sourceOffset + VISIBLE_SOURCES)
                sourceOffset = activeSource - VISIBLE_SOURCES + 1;
        }
        int sourceCount = total - 1;
        int maxOffset = Math.max(0, sourceCount - VISIBLE_SOURCES);
        sourceOffset = Math.max(0, Math.min(sourceOffset, maxOffset));
    }

    public List<Integer> visibleSources() {
        List<Integer> out = new ArrayList<>();
        int total = library.sourceCount() + 1;
        for (int tab = 0; tab < total; tab++) {
            if (tab == 0) {
                if (sourceOffset == 0) out.add(0);
            } else {
                int sourceIndex = tab - 1;
                if (sourceIndex >= sourceOffset && sourceIndex < sourceOffset + VISIBLE_SOURCES)
                    out.add(tab);
            }
        }
        return out;
    }

    public String sourceLabel(int tab) {
        if (tab == 0) return "All music";
        MusicSource s = library.source(tab - 1);
        return s == null ? "Music" : s.label;
    }

    public String activeSourceLabel() {
        if (online) {
            if (onlineView == VIEW_PLAYLISTS) return "Playlists";
            if (onlineFilter == 1) return "YT Albums";
            if (onlineFilter == 2) return "YT Lists";
            return "YT Songs";
        }
        return activeTab == 0 ? "All music" : sourceLabel(activeTab);
    }

    /** Online chips shown above the list when online; mirrors header strip. */
    public String onlineFilterLabel() {
        if (onlineView == VIEW_PLAYLISTS) return "My playlists";
        if (onlineView == VIEW_LIST) return listTitle.isEmpty() ? "YouTube playlist" : listTitle;
        return onlineFilter == 1 ? "YT Albums" : onlineFilter == 2 ? "YT Lists" : "YT Songs";
    }

    public String onlineSearchPlaceholder() {
        if (onlineView == VIEW_PLAYLISTS) return "Name, or paste a playlist link";
        if (onlineView == VIEW_LIST) return "Search songs or paste a link";
        if (onlineFilter == 1) return "Search albums";
        if (onlineFilter == 2) return "Search playlists or paste link";
        return "Search songs, artists or paste a link";
    }

    // ---- local library view ------------------------------------------------

    public int currentSourceFilter() { return activeTab <= 0 ? -1 : activeTab - 1; }

    private static char lowerAscii(char c) { return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c; }

    private static boolean containsIgnoreCase(String text, String query) {
        if (query == null || query.isEmpty()) return true;
        if (text == null || text.isEmpty()) return false;
        int ql = query.length(), tl = text.length();
        if (ql > tl) return false;
        for (int s = 0; s + ql <= tl; s++) {
            boolean same = true;
            for (int i = 0; i < ql; i++) {
                if (lowerAscii(text.charAt(s + i)) != lowerAscii(query.charAt(i))) { same = false; break; }
            }
            if (same) return true;
        }
        return false;
    }

    private static int compareIgnoreCase(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int n = Math.min(a.length(), b.length());
        for (int i = 0; i < n; i++) {
            char ca = lowerAscii(a.charAt(i)), cb = lowerAscii(b.charAt(i));
            if (ca != cb) return ca < cb ? -1 : 1;
        }
        return Integer.compare(a.length(), b.length());
    }

    private boolean trackMatches(MusicTrack t) {
        if (t == null) return false;
        int source = currentSourceFilter();
        if (source >= 0 && t.sourceIndex != source) return false;
        if (searchText.isEmpty()) return true;
        return containsIgnoreCase(t.title, searchText) || containsIgnoreCase(t.artist, searchText)
                || containsIgnoreCase(t.name, searchText) || containsIgnoreCase(t.path, searchText)
                || containsIgnoreCase(t.format, searchText);
    }

    private int compareTracks(MusicTrack left, MusicTrack right) {
        if (left == null) return right == null ? 0 : -1;
        if (right == null) return 1;
        if (sortMode == 2) {
            int artist = compareIgnoreCase(left.artist, right.artist);
            if (artist != 0) return artist;
        }
        String lt = left.title.isEmpty() ? left.name : left.title;
        String rt = right.title.isEmpty() ? right.name : right.title;
        return compareIgnoreCase(lt, rt);
    }

    public List<Integer> visibleIndices() {
        List<Integer> out = new ArrayList<>();
        int n = library.count();
        for (int i = 0; i < n; i++) {
            MusicTrack t = library.track(i);
            if (trackMatches(t)) out.add(i);
        }
        if (sortMode != 0) {
            out.sort((a, b) -> compareTracks(library.track(a), library.track(b)));
        }
        return out;
    }

    public int visibleCount() { return visibleIndices().size(); }

    public MusicTrack visibleTrack(int row) {
        List<Integer> idx = visibleIndices();
        if (row < 0 || row >= idx.size()) return null;
        return library.track(idx.get(row));
    }

    public int visibleIndexOfPath(String path) {
        if (path == null || path.isEmpty()) return -1;
        List<Integer> idx = visibleIndices();
        for (int i = 0; i < idx.size(); i++) {
            MusicTrack t = library.track(idx.get(i));
            if (t != null && t.path.equals(path)) return i;
        }
        return -1;
    }

    public int selectedGlobalIndex() {
        String sel = config.config().selectedAudio;
        if (sel == null || sel.isEmpty()) return -1;
        return library.globalIndexForPath(sel);
    }

    private static int randomVisibleIndex(int count, int current) {
        if (count <= 1) return 0;
        int r = java.util.concurrent.ThreadLocalRandom.current().nextInt(count - 1);
        if (r >= current && current >= 0) r++;
        return r;
    }

    public void selectTrack(int row) {
        List<Integer> idx = visibleIndices();
        if (row < 0 || row >= idx.size()) return;
        listContext = false;
        selectTrackInternal(idx.get(row), true, currentSourceFilter());
    }

    public void selectTrackInternal(int globalIndex, boolean autoplay, int playbackFilter) {
        MusicTrack track = library.track(globalIndex);
        if (track == null) return;
        startSerial++;
        config.saveSelected(track.path);
        if (autoplay) {
            int f = playbackFilter == -999 ? currentSourceFilter() : playbackFilter;
            if (f >= library.sourceCount()) f = -1;
            playbackSourceFilter = f;
            if (f >= 0) {
                MusicSource src = library.source(f);
                playbackSourcePath = src == null ? "" : src.path;
            } else {
                playbackSourcePath = "";
            }
            onlinePlay = new YtItem();
            radioMode = false;
            lastHandledErrorKey = "";
            engine.setVolumePercent(config.config().volumePercent);
            engine.playLocal(Paths.get(track.path), 0);
        }
        int visible = visibleIndexOfPath(track.path);
        if (visible >= 0) {
            int pageSize = 4;
            int p = visible / pageSize;
            if (p != page) page = p;
        }
    }

    private void restartLocal(String path) {
        startSerial++;
        onlinePlay = new YtItem();
        lastHandledErrorKey = "";
        engine.playLocal(Paths.get(path), 0);
    }

    // ---- search box --------------------------------------------------------

    public void setSearchText(String text) {
        searchText = text == null ? "" : text;
        if (searchText.length() > 180) searchText = searchText.substring(0, 180);
        page = 0;
    }

    public void appendSearchText(String text) {
        if (text == null || text.isEmpty()) return;
        StringBuilder sb = new StringBuilder(searchText);
        for (int i = 0; i < text.length() && sb.length() < 180; i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') continue;
            if (c < 0x20 && c != ' ') continue;
            sb.append(c);
        }
        searchText = sb.toString();
        page = 0;
    }

    public void backspaceSearch() {
        if (searchText.isEmpty()) return;
        int len = searchText.length() - 1;
        while (len > 0 && (searchText.charAt(len) & 0xC0) == 0x80) len--;
        searchText = searchText.substring(0, len);
        page = 0;
    }

    public void clearSearch() {
        searchText = "";
        page = 0;
    }

    public void submitSearchBox() {
        if (online && onlineView != VIEW_PLAYLISTS) submitOnlineSearch();
    }

    // ---- playback controls -------------------------------------------------

    public void togglePlayPause() {
        AudioEngine.Snapshot snap = engine.snapshot();
        if (snap.hasMedia && snap.path.startsWith("yt:")) {
            if (snap.playing) engine.pause();
            else if (snap.paused) engine.resume();
            else if (!onlinePlay.id.isEmpty()) startOnlineItem(onlinePlay);
            return;
        }
        if (online) {
            for (YtItem it : onlineItems) {
                if (it.kind == KIND_SONG || it.kind == KIND_LOCAL) {
                    startListItem(it);
                    break;
                }
            }
            return;
        }
        int selected = selectedGlobalIndex();
        if (selected < 0 || visibleIndexOfPath(config.config().selectedAudio) < 0) {
            List<Integer> vis = visibleIndices();
            if (!vis.isEmpty()) selected = vis.get(0);
        }
        MusicTrack track = library.track(selected);
        if (track != null) {
            if (snap.hasMedia && snap.path.equals(track.path)) {
                if (snap.playing) engine.pause();
                else if (snap.paused) engine.resume();
                else selectTrackInternal(selected, true, currentSourceFilter());
            } else {
                listContext = false;
                selectTrackInternal(selected, true, currentSourceFilter());
            }
        } else {
            List<Integer> vis = visibleIndices();
            if (!vis.isEmpty()) {
                listContext = false;
                selectTrackInternal(vis.get(0), true, currentSourceFilter());
            }
        }
    }

    public void stopPlayback() {
        engine.stop();
        lastCompletionSerial = engine.snapshot().completionSerial;
        lastHandledErrorKey = "";
    }

    public void seekFraction(float fraction) {
        AudioEngine.Snapshot snap = engine.snapshot();
        if (!snap.hasMedia || snap.durationMs <= 0) return;
        long target = (long) (TextUtil.clamp(fraction, 0f, 1f) * snap.durationMs);
        engine.seek(target);
    }

    public void cycleShuffle() {
        config.setShuffleEnabled(!config.config().shuffleEnabled);
        toast(config.config().shuffleEnabled ? "Shuffle on" : "Shuffle off");
    }

    public void cycleLoop() {
        config.setLoopMode((config.config().loopMode + 1) % 3);
        String label = config.config().loopMode == 0 ? "Loop off"
                : config.config().loopMode == 1 ? "Loop all" : "Loop one";
        toast(label);
    }

    public void toggleAutoRadio() {
        boolean now = !config.config().autoRadio;
        config.setAutoRadio(now);
        toast(now ? "Auto radio on: similar songs play after the queue" : "Auto radio off");
    }

    public void toggleMute() {
        int current = config.config().volumePercent;
        if (current > 0) {
            volumeBeforeMute = current;
            config.setVolumePercent(0);
            engine.setVolumePercent(0);
            toast("Muted");
        } else {
            int restored = volumeBeforeMute > 0 ? volumeBeforeMute : 80;
            config.setVolumePercent(restored);
            engine.setVolumePercent(restored);
            toast("Volume " + restored + "%");
        }
    }

    public void setVolumePercent(int percent) {
        int v = TextUtil.clampInt(percent, 0, 100);
        config.setVolumePercent(v);
        engine.setVolumePercent(v);
    }

    public void cycleSource() {
        int total = library.sourceCount() + 1;
        menuOpen = false;
        showLyrics = false;
        if (online) {
            if (onlineView == VIEW_PLAYLISTS) {
                online = false;
                activeTab = 0;
            } else {
                onlineView = VIEW_SEARCH;
                listSource = -1;
                listTitle = "";
                onlineState = STATE_IDLE;
                onlineItems.clear();
                onlineStatus = "";
                listOp++;
                if (onlineFilter < 2) onlineFilter++;
                else showPlaylistsView();
            }
        } else if (activeTab >= total - 1) {
            online = true;
            onlineView = VIEW_SEARCH;
            onlineFilter = 0;
            listSource = -1;
            listTitle = "";
            onlineItems.clear();
            onlineState = STATE_IDLE;
            onlineStatus = "";
            listOp++;
        } else {
            activeTab++;
        }
        page = 0;
        ensureSourceVisible();
    }

    public void showAllSources() {
        online = false;
        activeTab = 0;
        page = 0;
        showLyrics = false;
        menuOpen = false;
        ensureSourceVisible();
    }

    public void cycleSort() {
        if (online) {
            sortAction();
            return;
        }
        sortMode = (sortMode + 1) % 3;
        page = 0;
        showLyrics = false;
    }

    public void sortAction() {
        showLyrics = false;
        if (online) {
            if (onlineView == VIEW_LIST) leaveList();
            else if (onlineView == VIEW_PLAYLISTS) createPlaylistFromSearch();
            else submitOnlineSearch();
        } else {
            cycleSort();
        }
    }

    // ---- online search / lists / playlists ---------------------------------

    public static boolean looksLikeLink(String text) {
        if (text == null) return false;
        return text.contains("list=") || text.contains("youtube.com/") || text.contains("youtu.be/")
                || text.startsWith("http");
    }

    public static boolean isImportLink(String text) {
        if (text == null) return false;
        return text.contains("open.spotify.com/") || text.contains("spotify.link/")
                || text.contains("music.apple.com/");
    }

    public void setOnlineStatus(String text) { onlineStatus = text == null ? "" : text; }

    public void submitOnlineSearch() {
        if (onlineView == VIEW_PLAYLISTS) return;
        String q = searchText.trim();
        if (q.isEmpty()) {
            setOnlineStatus(onlineFilter == 0 ? "Type a song or artist first" : "Type a search first");
            return;
        }
        if (isImportLink(q)) { startImport(q); return; }
        if (looksLikeLink(q)) { openRemoteList(q, "", -1); return; }
        online = true;
        onlineView = VIEW_SEARCH;
        listSource = -1;
        listTitle = "";
        listBusy = false;
        onlineItems.clear();
        onlineState = STATE_BUSY;
        onlineStatus = "Searching...";
        page = 0;
        showLyrics = false;
        final long op = ++onlineOp;
        final int filter = onlineFilter;
        final String query = q;
        pool.execute(() -> {
            try {
                List<YtItem> res = YtService.search(query, filter);
                post(() -> {
                    if (op != onlineOp) return;
                    onlineItems.clear();
                    onlineItems.addAll(res);
                    onlineState = STATE_DONE;
                    onlineStatus = res.isEmpty() ? "" : res.size() + " results";
                    for (YtItem it : res) {
                        if (it.kind == KIND_SONG) { YtService.prefetch(it.id); break; }
                    }
                });
            } catch (Throwable t) {
                post(() -> {
                    if (op != onlineOp) return;
                    onlineState = STATE_FAILED;
                    onlineStatus = TextUtil.describe(t);
                });
            }
        });
    }

    private void saveBackState() {
        if (onlineView == VIEW_LIST) return;
        backView = onlineView;
        backItems.clear();
        backItems.addAll(onlineItems);
        backTitle = listTitle;
        backListSource = listSource;
    }

    public void leaveList() {
        listOp++;
        listBusy = false;
        listSource = -1;
        listTitle = "";
        listStatus = "";
        page = 0;
        onlineState = STATE_DONE;
        if (backView == VIEW_PLAYLISTS) {
            showPlaylistsView();
            return;
        }
        online = true;
        onlineView = VIEW_SEARCH;
        onlineItems.clear();
        onlineItems.addAll(backItems);
        listTitle = backTitle;
        listSource = backListSource;
        onlineStatus = onlineItems.isEmpty() ? "" : onlineItems.size() + " results";
        if (onlineItems.isEmpty()) onlineState = STATE_IDLE;
    }

    public void openRemoteList(String link, String titleHint, int sourceIndex) {
        if (link == null || link.isEmpty()) return;
        saveBackState();
        online = true;
        onlineView = VIEW_LIST;
        listSource = sourceIndex;
        listTitle = titleHint == null ? "" : titleHint;
        listBusy = true;
        listStatus = "Loading playlist...";
        onlineItems.clear();
        onlineState = STATE_BUSY;
        page = 0;
        showLyrics = false;
        final long op = ++listOp;
        final int stored = sourceIndex;
        pool.execute(() -> {
            try {
                YtService.ListResult res = YtService.openList(link);
                post(() -> {
                    if (op != listOp) return;
                    listBusy = false;
                    onlineItems.clear();
                    onlineItems.addAll(res.items);
                    onlineState = STATE_DONE;
                    listStatus = "";
                    if (listTitle.isEmpty() || listTitle.equals("YouTube playlist")) {
                        listTitle = res.title;
                        if (stored >= 0 && store.isLive(stored)) {
                            PlaylistStore.ListInfo li = store.at(stored);
                            if (li != null && li.name.equals("YouTube playlist")) {
                                store.renameList(stored, res.title);
                                listTitle = res.title;
                            }
                        }
                    }
                    for (YtItem it : res.items) {
                        if (it.kind == KIND_SONG) { YtService.prefetch(it.id); break; }
                    }
                });
            } catch (Throwable t) {
                post(() -> {
                    if (op != listOp) return;
                    listBusy = false;
                    onlineState = STATE_FAILED;
                    listStatus = TextUtil.describe(t);
                });
            }
        });
    }

    public void buildPlaylistRows() {
        onlineItems.clear();
        for (int i = 0; i < store.count(); i++) {
            PlaylistStore.ListInfo list = store.at(i);
            if (list == null) continue;
            if (onlineItems.size() >= YtService.MAX_RESULTS) break;
            YtItem item = new YtItem();
            item.kind = KIND_PLAYLIST_ROW;
            item.seconds = i;
            item.id = String.valueOf(i);
            item.title = list.name;
            item.artist = list.isLive() ? "YouTube playlist (live link)"
                    : list.items.size() + (list.items.size() == 1 ? " song" : " songs");
            onlineItems.add(item);
        }
        onlineState = STATE_DONE;
    }

    public void showPlaylistsView() {
        online = true;
        onlineView = VIEW_PLAYLISTS;
        listSource = -1;
        listTitle = "";
        listBusy = false;
        page = 0;
        listOp++;
        buildPlaylistRows();
        setOnlineStatus("");
    }

    public void openStoredList(int index) {
        PlaylistStore.ListInfo list = store.at(index);
        if (list == null) return;
        if (list.isLive()) {
            openRemoteList(list.link, list.name, index);
            return;
        }
        saveBackState();
        online = true;
        onlineView = VIEW_LIST;
        listSource = index;
        listTitle = list.name;
        listBusy = false;
        listStatus = "";
        page = 0;
        showLyrics = false;
        onlineItems.clear();
        listOp++;
        for (int i = 0; i < list.items.size() && onlineItems.size() < YtService.MAX_LIST_ITEMS; i++) {
            PlaylistStore.Item src = list.items.get(i);
            YtItem item = new YtItem();
            item.kind = src.kind == PlaylistStore.ITEM_LOCAL ? KIND_LOCAL : KIND_SONG;
            item.seconds = src.seconds;
            item.id = src.ref;
            item.title = src.title;
            item.artist = src.artist;
            onlineItems.add(item);
        }
        onlineState = STATE_DONE;
    }

    public void createPlaylistFromSearch() {
        String text = searchText == null ? "" : searchText.trim();
        if (isImportLink(text)) { startImport(text); return; }
        boolean isLink = looksLikeLink(text);
        if (text.isEmpty() && isLink) return;
        int index = store.create(isLink ? "YouTube playlist" : text, isLink ? text : "");
        if (index < 0) {
            toast("Playlist limit reached (" + PlaylistStore.MAX_LISTS + ")");
            return;
        }
        searchText = "";
        page = 0;
        buildPlaylistRows();
        if (isLink) {
            toast("Live playlist added, loading...");
            openStoredList(index);
        } else {
            PlaylistStore.ListInfo list = store.at(index);
            toast("Created \"" + (list == null ? "playlist" : list.name) + "\"");
            buildPlaylistRows();
        }
    }

    // ---- online item activation -------------------------------------------

    private static YtItem copyItem(YtItem src) {
        YtItem c = new YtItem();
        if (src != null) {
            c.id = src.id; c.title = src.title; c.artist = src.artist;
            c.thumb = src.thumb; c.seconds = src.seconds; c.kind = src.kind;
        }
        return c;
    }

    public boolean itemMatchesPath(YtItem item, String path) {
        if (item == null || path == null || path.isEmpty()) return false;
        if (item.kind == KIND_LOCAL) return item.id.equals(path);
        if (item.kind == KIND_SONG)
            return path.startsWith("yt:") && path.substring(3).equals(item.id);
        return false;
    }

    public int listIndexOfPath(String path) {
        for (int i = 0; i < onlineItems.size(); i++)
            if (itemMatchesPath(onlineItems.get(i), path)) return i;
        return -1;
    }

    public boolean itemIsPlaying(YtItem item) {
        AudioEngine.Snapshot snap = engine.snapshot();
        return snap.hasMedia && itemMatchesPath(item, snap.path);
    }

    public PlaylistStore.Item toStoreItem(YtItem item) {
        return new PlaylistStore.Item(item.id, item.title, item.artist, item.seconds,
                item.kind == KIND_LOCAL ? PlaylistStore.ITEM_LOCAL : PlaylistStore.ITEM_ONLINE);
    }

    public void activateOnlineRow(int row) {
        if (row < 0 || row >= onlineItems.size()) return;
        YtItem item = copyItem(onlineItems.get(row));
        radioMode = false;
        if (online && onlineView == VIEW_LIST && listSource == -3
                && (item.kind == KIND_SONG || item.kind == KIND_LOCAL)) {
            queueRemove(row);
            refreshQueueView();
        }
        if (item.kind == KIND_SONG || item.kind == KIND_LOCAL) startListItem(item);
        else if (item.kind == KIND_ALBUM || item.kind == KIND_YT_LIST)
            openRemoteList(item.id, item.title, -1);
        else if (item.kind == KIND_PLAYLIST_ROW) openStoredList(item.seconds);
    }

    public boolean startListItem(YtItem item) {
        if (item == null) return false;
        if (item.kind == KIND_LOCAL) {
            int global = library.globalIndexForPath(item.id);
            if (global < 0) {
                if (!Files.isRegularFile(Paths.get(item.id))) {
                    toast("Could not play this file (moved or deleted?)");
                    return false;
                }
                // Local item from a playlist that is not scanned: play directly.
                startSerial++;
                listContext = online && onlineView == VIEW_LIST;
                config.saveSelected(item.id);
                lastHandledErrorKey = "";
                onlinePlay = new YtItem();
                engine.playLocal(Paths.get(item.id), 0);
                return true;
            }
            listContext = online && onlineView == VIEW_LIST;
            selectTrackInternal(global, true, currentSourceFilter());
            listContext = online && onlineView == VIEW_LIST;
            return true;
        }
        if (item.kind == KIND_SONG) {
            listContext = false;
            startOnlineItem(item);
            return true;
        }
        return false;
    }

    public void startOnlineItem(YtItem item) {
        if (item == null || item.id == null || item.id.isEmpty()) return;
        startSerial++;
        onlinePlay = copyItem(item);
        onlinePlay.kind = KIND_SONG;
        String key = "yt:" + onlinePlay.id;
        config.saveSelected(key);
        lastHandledErrorKey = "";
        setOnlineStatus("");
        engine.setVolumePercent(config.config().volumePercent);
        engine.playRemote(onlinePlay.id, config.cacheDir().resolve("streams"), key,
                Math.max(0, onlinePlay.seconds) * 1000L, 0);
        // Look up the next song of the list while this one plays.
        for (int i = 0; i + 1 < onlineItems.size(); i++) {
            if (onlineItems.get(i).id.equals(onlinePlay.id)) {
                for (int n = i + 1; n < onlineItems.size(); n++) {
                    if (onlineItems.get(n).kind == KIND_SONG) {
                        YtService.prefetch(onlineItems.get(n).id);
                        break;
                    }
                }
                break;
            }
        }
    }

    // ---- queue -------------------------------------------------------------

    public boolean queuePush(YtItem item, boolean front) {
        if (item == null || item.id == null || item.id.isEmpty()) return false;
        if (queue.size() >= QUEUE_CAP) return false;
        YtItem copy = copyItem(item);
        if (front) queue.add(0, copy); else queue.add(copy);
        if (online && onlineView == VIEW_LIST && listSource == -3) refreshQueueView();
        return true;
    }

    public void queueRemove(int index) {
        if (index < 0 || index >= queue.size()) return;
        queue.remove(index);
        deleteConfirmIndex = -1;
    }

    public boolean queuePopAndStart() {
        while (!queue.isEmpty()) {
            YtItem item = queue.remove(0);
            if (online && onlineView == VIEW_LIST && listSource == -3) refreshQueueView();
            if (startListItem(item)) return true;
        }
        return false;
    }

    public void openQueueView() {
        saveBackState();
        online = true;
        onlineView = VIEW_LIST;
        listSource = -3;
        listTitle = "Up next";
        listBusy = false;
        listStatus = queue.isEmpty() ? "The queue is empty" : "";
        onlineState = STATE_DONE;
        page = 0;
        showLyrics = false;
        refreshQueueView();
    }

    public void refreshQueueView() {
        if (!(online && onlineView == VIEW_LIST && listSource == -3)) return;
        onlineItems.clear();
        for (int i = 0; i < queue.size() && onlineItems.size() < YtService.MAX_RESULTS; i++)
            onlineItems.add(copyItem(queue.get(i)));
        listStatus = queue.isEmpty() ? "The queue is empty" : "";
    }

    // ---- radio -------------------------------------------------------------

    private boolean requestRadio() {
        if (radioPending) return true;
        if (onlinePlay.kind != KIND_SONG || onlinePlay.id.length() != 11) return false;
        radioPending = true;
        radioSerial = startSerial;
        recordRadioRecent(onlinePlay.id);
        setOnlineStatus("Auto radio: finding similar songs...");
        final String seed = onlinePlay.id;
        final long serial = startSerial;
        pool.execute(() -> {
            try {
                List<YtItem> items = YtService.radio(seed);
                post(() -> pollRadioDone(items, serial));
            } catch (Throwable t) {
                post(() -> pollRadioDone(Collections.emptyList(), serial));
            }
        });
        return true;
    }

    private void recordRadioRecent(String id) {
        radioRecent[radioRecentPos] = id;
        radioRecentPos = (radioRecentPos + 1) % radioRecent.length;
    }

    private boolean isRecentRadio(String id) {
        for (String s : radioRecent) if (id.equals(s)) return true;
        for (YtItem q : queue) if (id.equals(q.id)) return true;
        return false;
    }

    private void pollRadioDone(List<YtItem> items, long serial) {
        radioPending = false;
        if (startSerial != serial) return;
        for (YtItem it : items) {
            if (queue.size() >= QUEUE_CAP) break;
            if (it == null || it.id == null || it.id.length() != 11) continue;
            if (isRecentRadio(it.id)) continue;
            YtItem copy = copyItem(it);
            copy.kind = KIND_SONG;
            if (copy.thumb.isEmpty())
                copy.thumb = "https://i.ytimg.com/vi/" + copy.id + "/mqdefault.jpg";
            if (queuePush(copy, false)) recordRadioRecent(copy.id);
        }
        if (!queue.isEmpty()) {
            radioMode = true;
            setOnlineStatus("");
            queuePopAndStart();
        } else {
            setOnlineStatus("Auto radio: nothing new found");
        }
    }

    // ---- advance / completion ---------------------------------------------

    public void advanceTrack(int direction, boolean fromCompletion) {
        AudioEngine.Snapshot snap = engine.snapshot();
        boolean yt = snap.hasMedia && snap.path.startsWith("yt:");
        boolean loopOne = fromCompletion && config.config().loopMode == 2;
        if (direction > 0 && !loopOne) {
            if (!queue.isEmpty() && queuePopAndStart()) return;
            if (yt && radioMode && config.config().autoRadio && requestRadio()) return;
        }
        long before = startSerial;
        advanceCore(direction, fromCompletion, snap);
        if (fromCompletion && direction > 0 && yt && !loopOne
                && startSerial == before && config.config().autoRadio) {
            requestRadio();
        }
    }

    public void advanceByButton(int direction) {
        advanceTrack(direction, false);
    }

    private void advanceCore(int direction, boolean fromCompletion, AudioEngine.Snapshot snap) {
        if (snap.hasMedia && snap.path.startsWith("yt:")) {
            advanceOnline(direction, fromCompletion, snap);
            return;
        }
        if (listContext && snap.hasMedia) {
            if (listIndexOfPath(snap.path) >= 0 || !fromCompletion) {
                advanceOnline(direction, fromCompletion, snap);
                return;
            }
            if (fromCompletion) return;
        }
        int sourceFilter = -1;
        if (snap.hasMedia) {
            sourceFilter = playbackSourceFilter;
            if (sourceFilter >= 0 && !playbackSourcePath.isEmpty()) {
                int remapped = library.sourceIndexForPath(playbackSourcePath);
                if (remapped >= 0) {
                    sourceFilter = remapped;
                    playbackSourceFilter = remapped;
                }
            }
        } else {
            sourceFilter = currentSourceFilter();
        }
        if (sourceFilter >= library.sourceCount()) sourceFilter = -1;
        int count = library.filteredCount(sourceFilter);
        if (count <= 0) return;

        int currentGlobal = snap.path.isEmpty() ? -1 : library.globalIndexForPath(snap.path);
        if (currentGlobal < 0) currentGlobal = selectedGlobalIndex();
        int current = library.filteredIndexOfGlobal(sourceFilter, currentGlobal);

        if (fromCompletion && config.config().loopMode == 2) {
            if (currentGlobal >= 0) {
                selectTrackInternal(currentGlobal, true, sourceFilter);
            } else if (!snap.path.isEmpty()) {
                restartLocal(snap.path);
            }
            return;
        }

        int next;
        if (config.config().shuffleEnabled) {
            next = randomVisibleIndex(count, current < 0 ? 0 : current);
        } else if (current < 0) {
            next = direction < 0 ? count - 1 : 0;
        } else {
            next = current + direction;
            if (next < 0) next = count - 1;
            if (next >= count) {
                if (fromCompletion && config.config().loopMode == 0) return;
                next = 0;
            }
        }
        if (fromCompletion && count == 1 && config.config().loopMode == 0) return;
        int nextGlobal = library.filteredGlobalIndex(sourceFilter, next);
        if (nextGlobal >= 0) selectTrackInternal(nextGlobal, true, sourceFilter);
    }

    private void advanceOnline(int direction, boolean fromCompletion, AudioEngine.Snapshot snap) {
        String playing = snap.hasMedia ? snap.path : "";
        if (playing.isEmpty()) return;
        boolean playingYt = playing.startsWith("yt:");
        int loopMode = config.config().loopMode;
        if (fromCompletion && loopMode == 2) {
            if (playingYt) {
                if (onlinePlay.id.isEmpty()) return;
                startOnlineItem(onlinePlay);
            } else {
                restartLocal(playing);
            }
            return;
        }
        int count = onlineItems.size();
        int current = listIndexOfPath(playing);
        if (count <= 0) return;
        if (current < 0 && fromCompletion) return;
        int songs = 0;
        for (YtItem it : onlineItems)
            if (it.kind == KIND_SONG || it.kind == KIND_LOCAL) songs++;
        if (songs == 0) return;
        if (fromCompletion && songs == 1 && loopMode == 0) return;
        int next;
        if (config.config().shuffleEnabled) {
            next = randomVisibleIndex(count, current < 0 ? 0 : current);
        } else if (current < 0) {
            next = direction < 0 ? count - 1 : 0;
        } else {
            next = current + direction;
            if (next < 0) next = count - 1;
            if (next >= count) {
                if (fromCompletion && loopMode == 0) return;
                next = 0;
            }
        }
        int step = direction < 0 ? -1 : 1;
        for (int guard = 0; guard < count; guard++) {
            int kind = onlineItems.get(next).kind;
            if (kind == KIND_SONG || kind == KIND_LOCAL) break;
            next += step;
            if (next < 0) next = count - 1;
            if (next >= count) next = 0;
        }
        startListItem(copyItem(onlineItems.get(next)));
    }

    // ---- rows / menu -------------------------------------------------------

    public int rowCount() {
        if (online) return onlineItems.size();
        return visibleCount();
    }

    public YtItem rowItem(int row) {
        if (online) {
            if (row < 0 || row >= onlineItems.size()) return null;
            return onlineItems.get(row);
        }
        MusicTrack t = visibleTrack(row);
        if (t == null) return null;
        YtItem item = new YtItem();
        item.kind = KIND_LOCAL;
        item.id = t.path;
        item.title = t.displayTitle();
        item.artist = t.displayArtist();
        item.seconds = (int) Math.min(Integer.MAX_VALUE, t.durationMs / 1000L);
        return item;
    }

    public void openMenuForRow(int row) {
        YtItem item = rowItem(row);
        if (item == null) return;
        menuItem = copyItem(item);
        menuRow = row;
        menuMode = 0;
        menuPage = 0;
        menuOpen = true;
        deleteConfirmIndex = -1;
        buildMenu();
    }

    public void closeMenu() {
        menuOpen = false;
        menuMode = 0;
        menuPage = 0;
        menuEntries.clear();
        deleteConfirmIndex = -1;
    }

    private void addMenu(String label, int action, int arg) {
        if (menuEntries.size() >= 8) return;
        menuEntries.add(new MenuEntry(label, action, arg));
    }

    public void buildMenu() {
        menuEntries.clear();
        YtItem item = menuItem;
        if (item == null) return;
        if (menuMode == 1) {
            addMenu("+ New playlist", MA_NEW_PLAYLIST, 0);
            int shown = 0, seen = 0;
            for (int i = 1; i < store.count(); i++) {
                if (store.isLive(i)) continue;
                if (seen++ < menuPage * 4) continue;
                if (shown >= 4) { addMenu("More...", MA_MORE, 0); break; }
                PlaylistStore.ListInfo li = store.at(i);
                addMenu(li == null ? "Playlist" : li.name, MA_ADD_TO, i);
                shown++;
            }
            return;
        }
        if (item.kind == KIND_SONG || item.kind == KIND_LOCAL) {
            if (online && onlineView == VIEW_LIST && listSource == -3) {
                addMenu("Remove from queue", MA_REMOVE_QUEUE, menuRow);
            } else {
                addMenu("Play next", MA_PLAY_NEXT, 0);
                addMenu("Add to queue", MA_ADD_QUEUE, 0);
            }
            boolean fav = store.inFavourites(item.id);
            addMenu(fav ? "Remove from favourites" : "Add to favourites", MA_FAV, 0);
            addMenu("Add to playlist...", MA_CHOOSE, 0);
            if (item.kind == KIND_SONG && item.artist != null && !item.artist.isEmpty())
                addMenu("More from this artist", MA_ARTIST, 0);
            String dlId = downloadIdOf(item);
            if (item.kind == KIND_SONG && !downloadedPath(item.id).isEmpty()
                    && !downloadActiveFor(item.id)) {
                addMenu("Download for offline", MA_DOWNLOAD, 0);
            } else if (!dlId.isEmpty() && (item.kind == KIND_LOCAL
                    || !downloadedPath(item.id).isEmpty())) {
                addMenu("Delete download", MA_DELETE_DOWNLOAD, 0);
            }
            if (online && onlineView == VIEW_LIST && listSource >= 0 && !store.isLive(listSource))
                addMenu("Remove from this playlist", MA_REMOVE_FROM_LIST, menuRow);
            if (online && onlineView == VIEW_LIST && listSource == -1 && onlineItems.size() > 1)
                addMenu("Copy list to my playlists", MA_COPY_LIST, 0);
            if (!queue.isEmpty() && !(online && onlineView == VIEW_LIST && listSource == -3))
                addMenu("View queue (" + queue.size() + ")", MA_VIEW_QUEUE, 0);
        } else if (item.kind == KIND_ALBUM || item.kind == KIND_YT_LIST) {
            addMenu("Open", MA_OPEN, 0);
            addMenu("Save as live playlist", MA_SAVE_LIVE, 0);
        } else if (item.kind == KIND_PLAYLIST_ROW) {
            addMenu("Open", MA_OPEN, 0);
            if (item.seconds > 0) {
                addMenu("Rename (name in search box)", MA_RENAME, item.seconds);
                MenuEntry del = new MenuEntry(deleteConfirmIndex == -2 ? "Tap again to delete" : "Delete playlist",
                        MA_DELETE, 0);
                menuEntries.add(del);
            }
        }
    }

    public void activateMenu(int slot) {
        if (slot < 0 || slot >= menuEntries.size()) { closeMenu(); return; }
        MenuEntry entry = menuEntries.get(slot);
        int action = entry.action;
        int arg = entry.arg;
        YtItem item = copyItem(menuItem);
        switch (action) {
            case MA_FAV -> {
                boolean now = store.toggleFavourite(toStoreItem(item));
                toast(now ? "Added to favourites" : "Removed from favourites");
                if (!now && online && onlineView == VIEW_LIST && listSource == 0)
                    openStoredList(0);
                closeMenu();
            }
            case MA_PLAY_NEXT, MA_ADD_QUEUE -> {
                if (queuePush(item, action == MA_PLAY_NEXT)) {
                    toast(action == MA_PLAY_NEXT ? "Plays next (" + queue.size() + " in queue)"
                            : "Added to queue (" + queue.size() + ")");
                } else {
                    toast("Queue is full");
                }
                closeMenu();
            }
            case MA_COPY_LIST -> { closeMenu(); copyListToPlaylist(); }
            case MA_VIEW_QUEUE -> { closeMenu(); openQueueView(); }
            case MA_REMOVE_QUEUE -> {
                queueRemove(arg);
                refreshQueueView();
                toast("Removed from queue");
                closeMenu();
            }
            case MA_CHOOSE -> {
                menuMode = 1;
                menuPage = 0;
                buildMenu();
            }
            case MA_MORE -> {
                menuPage++;
                buildMenu();
                if (menuEntries.size() <= 1) {
                    menuPage = 0;
                    buildMenu();
                }
            }
            case MA_NEW_PLAYLIST -> {
                String name = !searchText.isEmpty() && !looksLikeLink(searchText) ? searchText : "";
                int index = store.create(name, "");
                if (index < 0) {
                    toast("Playlist limit reached");
                } else {
                    int added = store.add(index, toStoreItem(item));
                    PlaylistStore.ListInfo li = store.at(index);
                    String n = li == null ? "playlist" : li.name;
                    toast(added == 1 ? "Added to \"" + n + "\"" : "Could not add to \"" + n + "\"");
                }
                closeMenu();
            }
            case MA_ADD_TO -> {
                int result = store.add(arg, toStoreItem(item));
                PlaylistStore.ListInfo li = store.at(arg);
                String n = li == null ? "playlist" : li.name;
                if (result == 1) toast("Added to \"" + n + "\"");
                else if (result == 0) toast("Already in \"" + n + "\"");
                else toast("Could not add (playlist full or path too long)");
                closeMenu();
            }
            case MA_ARTIST -> {
                closeMenu();
                searchText = item.artist == null ? "" : item.artist;
                online = true;
                onlineFilter = 1;
                onlineView = VIEW_SEARCH;
                listSource = -1;
                listTitle = "";
                submitOnlineSearch();
            }
            case MA_DOWNLOAD -> { closeMenu(); queueDownload(item); }
            case MA_DELETE_DOWNLOAD -> { closeMenu(); deleteDownload(item); }
            case MA_REMOVE_FROM_LIST -> {
                if (listSource >= 0 && store.removeItem(listSource, arg)) {
                    toast("Removed from playlist");
                    openStoredList(listSource);
                }
                closeMenu();
            }
            case MA_OPEN -> { closeMenu(); activateOnlineRow(menuRow); }
            case MA_SAVE_LIVE -> {
                int index = store.create(item.title == null || item.title.isEmpty()
                        ? "YouTube playlist" : item.title, item.id);
                if (index < 0) toast("Playlist limit reached");
                else toast("Saved \"" + item.title + "\" to Playlists");
                closeMenu();
            }
            case MA_RENAME -> {
                if (!searchText.isEmpty() && store.renameList(item.seconds, searchText)) {
                    toast("Renamed");
                    searchText = "";
                    buildPlaylistRows();
                } else {
                    toast("Type the new name in the search box first");
                }
                closeMenu();
            }
            case MA_DELETE -> {
                if (deleteConfirmIndex != -2) {
                    deleteConfirmIndex = -2;
                    entry.label = "Tap again to delete";
                    return;
                }
                if (store.remove(item.seconds)) {
                    toast("Playlist deleted");
                    buildPlaylistRows();
                    page = 0;
                }
                closeMenu();
            }
            default -> closeMenu();
        }
    }

    private void copyListToPlaylist() {
        int index = store.create(listTitle.isEmpty() ? "Copied playlist" : listTitle, "");
        if (index < 0) { toast("Playlist limit reached"); return; }
        int added = 0;
        for (YtItem it : onlineItems) {
            if (it.kind != KIND_SONG && it.kind != KIND_LOCAL) continue;
            if (store.add(index, toStoreItem(it)) == 1) added++;
        }
        PlaylistStore.ListInfo li = store.at(index);
        toast("Copied " + added + " songs to \"" + (li == null ? "playlist" : li.name) + "\"");
    }

    // ---- toast -------------------------------------------------------------

    public void toast(String text) {
        toastText = TextUtil.clean(text, 84);
        toastUntilMs = System.currentTimeMillis() + 3500L;
        toastSerial++;
    }

    public boolean toastVisible() { return !toastText.isEmpty() && System.currentTimeMillis() < toastUntilMs; }

    // ---- downloads ---------------------------------------------------------

    public boolean inDownloads(String path) {
        if (path == null) return false;
        String dir = config.downloadsDir().toAbsolutePath().normalize().toString();
        return path.startsWith(dir + "/");
    }

    public String downloadedPath(String videoId) {
        if (videoId == null || videoId.isEmpty() || videoId.length() > 20) return "";
        Path dir = config.downloadsDir();
        Path m4a = dir.resolve(videoId + ".m4a");
        if (Files.isRegularFile(m4a)) return m4a.toString();
        Path mka = dir.resolve(videoId + ".mka");
        if (Files.isRegularFile(mka)) return mka.toString();
        return "";
    }

    public String downloadIdOf(YtItem item) {
        if (item == null) return "";
        if (item.kind == KIND_SONG) return item.id == null ? "" : item.id;
        if (item.kind == KIND_LOCAL && inDownloads(item.id)) {
            String name = item.id;
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            int dot = name.lastIndexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            return name;
        }
        return "";
    }

    public boolean downloadActiveFor(String videoId) {
        if (videoId == null || videoId.isEmpty()) return false;
        if (downloadActive && downloadCurrent != null && videoId.equals(downloadCurrent.id)) return true;
        for (YtItem q : downloadQueue) if (videoId.equals(q.id)) return true;
        return false;
    }

    public boolean isDownloaded(YtItem item) {
        if (item == null) return false;
        if (item.kind == KIND_SONG) return !downloadedPath(item.id).isEmpty();
        if (item.kind == KIND_LOCAL) return inDownloads(item.id);
        return false;
    }

    public void queueDownload(YtItem item) {
        if (item == null || item.kind != KIND_SONG || item.id == null || item.id.isEmpty()
                || item.id.length() > 20) return;
        if (!downloadedPath(item.id).isEmpty()) { toast("Already downloaded"); return; }
        if (downloadActiveFor(item.id)) { toast("Already downloading"); return; }
        if (downloadQueue.size() >= MAX_DOWNLOAD_QUEUE) { toast("Download queue is full"); return; }
        YtItem job = copyItem(item);
        if (job.thumb == null || job.thumb.isEmpty())
            job.thumb = "https://i.ytimg.com/vi/" + job.id + "/mqdefault.jpg";
        downloadQueue.add(job);
        onlineStatus = "Downloading: " + (job.title.isEmpty() ? job.id : job.title);
        toast("Downloading: " + (job.title.isEmpty() ? job.id : job.title));
        if (!downloadActive) startNextDownload();
    }

    private void startNextDownload() {
        while (!downloadActive && !downloadQueue.isEmpty()) {
            YtItem job = downloadQueue.remove(0);
            downloadCurrent = job;
            downloadPercent = 0;
            downloadActive = true;
            final YtItem current = job;
            pool.execute(() -> {
                try {
                    YtService.download(current.id, config.downloadsDir(), current.title,
                            current.artist, Math.max(0, current.seconds), current.thumb,
                            percent -> downloadPercent = percent);
                    post(() -> {
                        downloadActive = false;
                        downloadPercent = -1;
                        toast("Downloaded: " + (current.title.isEmpty() ? current.id : current.title));
                        rescan();
                        startNextDownload();
                    });
                } catch (Throwable t) {
                    post(() -> {
                        downloadActive = false;
                        downloadPercent = -1;
                        toast("Download failed: " + TextUtil.describe(t));
                        startNextDownload();
                    });
                }
            });
        }
    }

    public void deleteDownload(YtItem item) {
        String id = downloadIdOf(item);
        if (id.isEmpty()) return;
        Path dir = config.downloadsDir();
        String[] exts = {".m4a", ".mka", ".info", ".jpg", ".lrc", ".m4a.part", ".mka.part"};
        for (String ext : exts) {
            try { Files.deleteIfExists(dir.resolve(id + ext)); } catch (IOException ignored) { }
        }
        toast("Download deleted");
        rescan();
    }

    /** Player strip download button: queue current online track or delete if downloaded. */
    public void downloadButtonAction() {
        if (!onlinePlay.id.isEmpty()) {
            YtItem it = copyItem(onlinePlay);
            it.kind = KIND_SONG;
            if (!downloadedPath(it.id).isEmpty()) deleteDownload(it);
            else queueDownload(it);
        }
    }

    // ---- Spotify / Apple import -------------------------------------------

    public void startImport(String link) {
        if (importActive) {
            setOnlineStatus("An import is already running...");
            return;
        }
        importActive = true;
        importStatusText = "Importing: reading the playlist page...";
        setOnlineStatus(importStatusText);
        pool.execute(() -> {
            try {
                YtService.ImportResult res = YtService.importPlaylist(link,
                        new YtService.ImportProgress() {
                            @Override public void onProgress(int done, int total, String name) {
                                String text = "Importing \"" + (name == null ? "" : name) + "\": "
                                        + done + " / " + total + " songs matched...";
                                importStatusText = text;
                                post(() -> { if (importActive) setOnlineStatus(importStatusText); });
                            }
                            @Override public boolean isCancelled() { return false; }
                        });
                post(() -> finishImport(res));
            } catch (Throwable t) {
                post(() -> {
                    importActive = false;
                    String msg = "Import failed: " + TextUtil.describe(t);
                    setOnlineStatus(msg);
                    toast("Import failed");
                });
            }
        });
    }

    private void finishImport(YtService.ImportResult res) {
        importActive = false;
        int index = store.create(res.name == null || res.name.isEmpty() ? "Imported playlist" : res.name, "");
        if (index < 0) {
            setOnlineStatus("Playlist limit reached: delete a playlist first");
            toast("Playlist limit reached");
            return;
        }
        int added = 0;
        for (YtItem it : res.found) {
            if (store.add(index, toStoreItem(it)) == 1) added++;
        }
        int missed = res.missed == null ? 0 : res.missed.size();
        openStoredList(index);
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < res.missed.size() && i < 3; i++) {
            if (i > 0) names.append("; ");
            names.append(res.missed.get(i));
        }
        String text;
        if (missed > 0)
            text = "Imported " + added + ". Not found (" + missed + "): " + names
                    + (missed > 3 ? "..." : "");
        else
            text = "Imported all " + added + " songs";
        setOnlineStatus(text);
        toast("Imported \"" + (res.name == null ? "" : res.name) + "\": " + added + " songs");
    }

    // ---- lyrics ------------------------------------------------------------

    public boolean lyricsWanted() {
        return showLyrics || config.config().showLyricsOverlay || config.config().lyricsStyle == 2;
    }

    public int currentLyricIndex() {
        AudioEngine.Snapshot snap = engine.snapshot();
        return LyricsService.currentIndex(lyrics, snap.positionMs);
    }

    private Path offlineLyricsPath(String key) {
        if (key.startsWith("yt:")) {
            String id = key.substring(3);
            if (id.length() > 20) return null;
            return config.downloadsDir().resolve(id + ".lrc");
        }
        if (inDownloads(key)) {
            int dot = key.lastIndexOf('.');
            String base = dot > key.lastIndexOf('/') ? key.substring(0, dot) : key;
            Path p = Paths.get(base + ".lrc");
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    private void updateLyricsFetch() {
        if (!lyricsWanted()) return;
        AudioEngine.Snapshot snap = engine.snapshot();
        String key = snap.hasMedia ? snap.path : "";
        if (key.equals(lyricsKey)) return;
        if (key.startsWith("yt:") && !key.substring(3).equals(onlinePlay.id)) return;
        lyricsKey = key;
        lyricsOp++;
        lyrics.clear();
        lyricsState = STATE_IDLE;
        lyricsMessage = "";
        if (key.isEmpty()) return;

        Path offline = offlineLyricsPath(key);
        if (offline != null && Files.isRegularFile(offline)) {
            try {
                List<LyricsService.Line> lines = LyricsService.loadLrcFile(offline);
                if (!lines.isEmpty()) {
                    lyrics.addAll(lines);
                    lyricsState = STATE_DONE;
                    return;
                }
            } catch (Throwable ignored) { }
        }

        final long op = lyricsOp;
        final String fetchKey = key;
        final String artist;
        final String title;
        final int seconds;
        if (key.startsWith("yt:")) {
            artist = onlinePlay.artist == null ? "" : onlinePlay.artist;
            title = onlinePlay.title == null ? "" : onlinePlay.title;
            seconds = onlinePlay.seconds > 0 ? onlinePlay.seconds
                    : (int) (snap.durationMs / 1000L);
        } else {
            int global = library.globalIndexForPath(key);
            MusicTrack track = global >= 0 ? library.track(global) : null;
            if (track == null) {
                lyricsState = STATE_FAILED;
                lyricsMessage = "Track not in library";
                return;
            }
            artist = track.artist == null ? "" : track.artist;
            title = track.displayTitle();
            seconds = snap.durationMs > 0 ? (int) (snap.durationMs / 1000L)
                    : (int) (track.durationMs / 1000L);
        }
        lyricsState = STATE_BUSY;
        lyricsMessage = "Searching lyrics...";
        pool.execute(() -> {
            try {
                String lrc = LyricsService.findSyncedLyrics(artist, title, seconds);
                List<LyricsService.Line> lines =
                        lrc == null ? Collections.emptyList() : LyricsService.parseLrc(lrc);
                if (lrc != null && !lines.isEmpty()) {
                    // Save next to downloaded songs for offline reuse.
                    try {
                        Path save = null;
                        if (fetchKey.startsWith("yt:")) {
                            String id = fetchKey.substring(3);
                            if (!downloadedPath(id).isEmpty())
                                save = config.downloadsDir().resolve(id + ".lrc");
                        } else if (inDownloads(fetchKey)) {
                            int dot = fetchKey.lastIndexOf('.');
                            String base = dot > fetchKey.lastIndexOf('/') ? fetchKey.substring(0, dot) : fetchKey;
                            save = Paths.get(base + ".lrc");
                        }
                        if (save != null) Files.writeString(save, lrc, StandardCharsets.UTF_8);
                    } catch (Throwable ignored) { }
                }
                post(() -> {
                    if (op != lyricsOp) return;
                    lyrics.clear();
                    if (!lines.isEmpty()) {
                        lyrics.addAll(lines);
                        lyricsState = STATE_DONE;
                        lyricsMessage = "";
                    } else {
                        lyricsState = STATE_FAILED;
                        lyricsMessage = "No synced lyrics found";
                    }
                });
            } catch (Throwable t) {
                post(() -> {
                    if (op != lyricsOp) return;
                    lyricsState = STATE_FAILED;
                    lyricsMessage = "Lyrics lookup failed: " + TextUtil.describe(t);
                });
            }
        });
    }

    public void toggleLyricsPanel() {
        showLyrics = !showLyrics;
        if (showLyrics) updateLyricsFetch();
    }

    // ---- scanning ----------------------------------------------------------

    public void rescan() {
        if (scanning) {
            scanAgain = true;
            return;
        }
        scanAgain = false;
        scanning = true;
        final ConfigManager.Config cfg = config.config();
        pool.execute(() -> {
            try {
                library.setDownloadsDir(config.downloadsDir().toString());
                library.scan(cfg, () -> false);
            } catch (Throwable ignored) { }
            post(this::onScanFinished);
        });
    }

    private boolean scanAgain;

    private void onScanFinished() {
        scanning = false;
        ensureSourceVisible();
        int maxPage = Math.max(0, (rowCount() - 1) / 4);
        if (page > maxPage) page = maxPage;
        if (scanAgain) {
            scanAgain = false;
            rescan();
        }
    }

    // ---- tick --------------------------------------------------------------

    public void tick() {
        Runnable r;
        while ((r = mainTasks.poll()) != null) {
            try { r.run(); } catch (Throwable ignored) { }
        }
        covers.poll();

        if (config.pollForExternalChange()) {
            restorePanelUiState();
            engine.setVolumePercent(config.config().volumePercent);
            rescan();
        }

        AudioEngine.Snapshot snap = engine.snapshot();
        if (snap.completed && snap.completionSerial != lastCompletionSerial) {
            lastCompletionSerial = snap.completionSerial;
            advanceTrack(1, true);
        }
        String errKey = snap.path + "|" + snap.error;
        if (!snap.error.isEmpty() && snap.hasMedia && !errKey.equals(lastHandledErrorKey)) {
            lastHandledErrorKey = errKey;
            String msg = "Could not play this track: " + snap.error;
            if (snap.path.startsWith("yt:")) setOnlineStatus(msg);
            else toast(msg);
            if (!snap.path.startsWith("yt:")) lastCompletionSerial = snap.completionSerial;
        }
        if (importActive && !importStatusText.isEmpty()) setOnlineStatus(importStatusText);
        if (downloadActive && downloadCurrent != null) {
            // status is shown on the strip; keep onlineStatus clear for list errors
        }
        if (lyricsWanted()) updateLyricsFetch();
    }
}
