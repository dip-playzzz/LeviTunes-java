package com.levitunes.library;

import java.util.Locale;

public final class MusicTrack {
    public String path = "";
    public String name = "";
    public String title = "";
    public String artist = "";
    public String format = "AUDIO";
    public String artworkId = "";
    public int sourceIndex = -1;
    public int metadataState = 0;   // 0 = unchecked, 1 = no art, 2 = art registered
    public long durationMs;

    public String displayTitle() { return title == null || title.isEmpty() ? name : title; }
    public String displayArtist() { return artist == null || artist.isEmpty() ? "Unknown artist" : artist; }
    public String lowerFormat() { return format == null ? "" : format.toUpperCase(Locale.ROOT); }
}
