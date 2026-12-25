package com.levitunes.online;

/** One YouTube Music search / playlist / radio entry. */
public final class YtItem {
    public static final int KIND_SONG = 0;
    public static final int KIND_ALBUM = 1;
    public static final int KIND_PLAYLIST = 2;

    public String id = "";      // video id for songs, URL for albums / playlists
    public String title = "";
    public String artist = "";
    public String thumb = "";   // cover URL, "" when unknown
    public int seconds;         // songs: duration; albums playlists: track count
    public int kind = KIND_SONG;

    public YtItem() { }

    public YtItem(String id, String title, String artist, int seconds, int kind) {
        this.id = id == null ? "" : id;
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.seconds = seconds;
        this.kind = kind;
    }
}
