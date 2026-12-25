package com.levitunes.library;

import com.levitunes.LeviTunesMod;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * User playlists and favourites, saved in {@code <modRoot>/playlists.tsv}.
 * Format and limits are identical to v1.12.4: list 0 is always "Favourites",
 * a non-empty link marks a live YouTube playlist, up to 12 lists and 120 items.
 */
public final class PlaylistStore {
    public static final int MAX_LISTS = 12;
    public static final int MAX_ITEMS = 120;
    public static final int NAME_CAP = 48;
    public static final int REF_CAP = 224;
    public static final int LINK_CAP = 200;
    public static final int ITEM_ONLINE = 0;
    public static final int ITEM_LOCAL = 5;

    public static final class Item {
        public String ref = "";
        public String title = "";
        public String artist = "";
        public int seconds;
        public int kind = ITEM_ONLINE;   // ITEM_ONLINE or ITEM_LOCAL

        public Item() { }

        public Item(String ref, String title, String artist, int seconds, int kind) {
            this.ref = ref == null ? "" : ref;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.seconds = seconds;
            this.kind = kind == ITEM_LOCAL ? ITEM_LOCAL : ITEM_ONLINE;
        }
    }

    public static final class ListInfo {
        public String name = "";
        public String link = "";
        public final List<Item> items = new ArrayList<>();

        public boolean isLive() { return !link.isEmpty(); }
    }

    private final List<ListInfo> lists = new ArrayList<>();
    private Path path;
    private boolean loaded;

    public synchronized void load(Path modRoot) {
        lists.clear();
        this.path = modRoot.resolve("playlists.tsv");
        loaded = true;
        if (Files.isRegularFile(path)) {
            try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                String line;
                ListInfo current = null;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) continue;
                    String[] f = line.split("\t", -1);
                    if (f[0].equals("L") && f.length >= 2 && lists.size() < MAX_LISTS) {
                        current = new ListInfo();
                        current.name = cap(clean(f[1]), NAME_CAP);
                        if (f.length >= 3) current.link = cap(clean(f[2]), LINK_CAP);
                        lists.add(current);
                    } else if (f[0].equals("I") && f.length >= 6 && current != null) {
                        if (current.items.size() >= MAX_ITEMS) continue;
                        Item item = new Item();
                        item.kind = parseInt(f[1]) == ITEM_LOCAL ? ITEM_LOCAL : ITEM_ONLINE;
                        item.seconds = parseInt(f[2]);
                        item.ref = cap(clean(f[3]), REF_CAP);
                        item.title = cap(clean(f[4]), 96);
                        item.artist = cap(clean(f[5]), 64);
                        if (!item.ref.isEmpty()) current.items.add(item);
                    }
                }
            } catch (IOException e) {
                LeviTunesMod.LOGGER.warn("LeviTunes: cannot read playlists.tsv", e);
            }
        }
        ensureFavourites();
    }

    private void ensureFavourites() {
        if (!lists.isEmpty() && lists.get(0).name.equals("Favourites")) return;
        while (lists.size() >= MAX_LISTS) lists.remove(lists.size() - 1);
        ListInfo fav = new ListInfo();
        fav.name = "Favourites";
        lists.add(0, fav);
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static String cap(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    public synchronized int count() { return lists.size(); }

    public synchronized ListInfo at(int index) {
        return index >= 0 && index < lists.size() ? lists.get(index) : null;
    }

    public synchronized boolean isLive(int index) {
        ListInfo l = at(index);
        return l != null && !l.link.isEmpty();
    }

    public synchronized void save() {
        if (!loaded || path == null) return;
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                for (ListInfo l : lists) {
                    w.write("L\t" + l.name + "\t" + l.link + "\n");
                    for (Item item : l.items) {
                        w.write("I\t" + item.kind + "\t" + item.seconds + "\t" + item.ref + "\t"
                                + item.title + "\t" + item.artist + "\n");
                    }
                }
            }
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LeviTunesMod.LOGGER.warn("LeviTunes: cannot write {}", temp, e);
        }
    }

    /** Returns the new index, or -1 when the limit is reached. */
    public synchronized int create(String name, String link) {
        if (lists.size() >= MAX_LISTS) return -1;
        ListInfo l = new ListInfo();
        l.name = cap(clean(name), NAME_CAP);
        if (l.name.isEmpty()) l.name = "Playlist " + lists.size();
        l.link = cap(clean(link), LINK_CAP);
        lists.add(l);
        save();
        return lists.size() - 1;
    }

    public synchronized boolean renameList(int index, String name) {
        if (index <= 0 || index >= lists.size() || name == null || name.isEmpty()) return false;
        lists.get(index).name = cap(clean(name), NAME_CAP);
        save();
        return true;
    }

    public synchronized boolean remove(int index) {
        if (index <= 0 || index >= lists.size()) return false;
        lists.remove(index);
        save();
        return true;
    }

    public synchronized boolean contains(int index, String ref) {
        ListInfo l = at(index);
        if (l == null || ref == null) return false;
        for (Item item : l.items)
            if (item.ref.equals(ref)) return true;
        return false;
    }

    public synchronized boolean inFavourites(String ref) {
        return contains(0, ref);
    }

    /** 1 = added, 0 = already present, -1 = full / invalid / live list. */
    public synchronized int add(int index, Item item) {
        if (item == null || index < 0 || index >= lists.size()) return -1;
        ListInfo l = lists.get(index);
        if (l.isLive() || item.ref.isEmpty() || item.ref.length() >= REF_CAP - 1) return -1;
        if (contains(index, item.ref)) return 0;
        if (l.items.size() >= MAX_ITEMS) return -1;
        l.items.add(new Item(clean(item.ref), cap(clean(item.title), 96),
                cap(clean(item.artist), 64), item.seconds,
                item.kind == ITEM_LOCAL ? ITEM_LOCAL : ITEM_ONLINE));
        save();
        return 1;
    }

    public synchronized boolean removeItem(int index, int itemIndex) {
        if (index < 0 || index >= lists.size()) return false;
        ListInfo l = lists.get(index);
        if (itemIndex < 0 || itemIndex >= l.items.size()) return false;
        l.items.remove(itemIndex);
        save();
        return true;
    }

    /** Removes from Favourites when present, adds otherwise; true when favourite afterwards. */
    public synchronized boolean toggleFavourite(Item item) {
        if (lists.isEmpty()) return false;
        ListInfo l = lists.get(0);
        for (int i = 0; i < l.items.size(); i++) {
            if (l.items.get(i).ref.equals(item.ref)) {
                removeItem(0, i);
                return false;
            }
        }
        return add(0, item) == 1;
    }
}
