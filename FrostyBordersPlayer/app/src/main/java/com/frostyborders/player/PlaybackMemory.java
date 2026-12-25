package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Remembers where each video was left, and its bookmarks. Kept on the device in app storage. */
final class PlaybackMemory {
    private final SharedPreferences positions, bookmarks, recent, watched;

    PlaybackMemory(Context ctx) {
        watched = ctx.getSharedPreferences("watched", Context.MODE_PRIVATE);
        recent = ctx.getSharedPreferences("recent", Context.MODE_PRIVATE);
        positions = ctx.getSharedPreferences("positions", Context.MODE_PRIVATE);
        bookmarks = ctx.getSharedPreferences("bookmarks", Context.MODE_PRIVATE);
    }

    private static String key(Uri u) { return u.toString(); }

    /** Saved position in ms, 0 if none. */
    long position(Uri u) { return u == null ? 0 : positions.getLong(key(u), 0); }

    /** Saves where the video is. Near the start or the end it forgets instead (finished or barely begun). */
    void savePosition(Uri u, long ms, long durationMs) {
        if (u == null) return;
        boolean nearEnd = durationMs > 0 && (ms >= durationMs - 15000 || ms >= durationMs * 0.98);
        if (nearEnd) setWatched(u, true);
        if (ms < 5000 || nearEnd) positions.edit().remove(key(u)).apply();
        else positions.edit().putLong(key(u), ms).apply();
    }

    void clearPosition(Uri u) { if (u != null) positions.edit().remove(key(u)).apply(); }

    /** Bookmarks in ms, sorted. */
    List<Long> bookmarks(Uri u) {
        List<Long> out = new ArrayList<>();
        if (u == null) return out;
        String s = bookmarks.getString(key(u), "");
        for (String part : s.split(",")) {
            try { if (!part.isEmpty()) out.add(Long.parseLong(part)); } catch (NumberFormatException ignored) { }
        }
        Collections.sort(out);
        return out;
    }

    void addBookmark(Uri u, long ms) {
        List<Long> list = bookmarks(u);
        for (long b : list) if (Math.abs(b - ms) < 1000) return;   // already there
        list.add(ms);
        write(u, list);
    }

    void removeBookmark(Uri u, long ms) {
        List<Long> list = bookmarks(u);
        list.remove(Long.valueOf(ms));
        write(u, list);
    }

    private void write(Uri u, List<Long> list) {
        Collections.sort(list);
        StringBuilder sb = new StringBuilder();
        for (long b : list) { if (sb.length() > 0) sb.append(','); sb.append(b); }
        if (sb.length() == 0) bookmarks.edit().remove(key(u)).apply();
        else bookmarks.edit().putString(key(u), sb.toString()).apply();
    }

    // ---- The most recent file and the list it was played from (main screen: Continue playing) ----

    void setRecent(List<Uri> playlist, int index, String name) {
        if (playlist == null || playlist.isEmpty()) return;
        int from = Math.max(0, Math.min(index - 1500, playlist.size() - 3000)), to = Math.min(playlist.size(), from + 3000);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) { if (sb.length() > 0) sb.append('\n'); sb.append(playlist.get(i)); }
        recent.edit().putString("list", sb.toString()).putInt("index", index - from)
                .putString("name", name == null ? "" : name).apply();
    }

    /** The list the most recent file was played from (empty if none). */
    ArrayList<Uri> recentPlaylist() {
        ArrayList<Uri> out = new ArrayList<>();
        String s = recent.getString("list", "");
        if (s.isEmpty()) return out;
        for (String u : s.split("\n")) if (!u.isEmpty()) out.add(Uri.parse(u));
        return out;
    }

    int recentIndex() { return recent.getInt("index", 0); }
    String recentName() { return recent.getString("name", ""); }

    /** Watched to the end (the folder list dims these). */
    boolean isWatched(Uri u) { return u != null && watched.getBoolean(key(u), false); }

    void setWatched(Uri u, boolean w) {
        if (u == null) return;
        if (w) watched.edit().putBoolean(key(u), true).apply();
        else watched.edit().remove(key(u)).apply();
    }

    void clearAll() {
        watched.edit().clear().apply();
        positions.edit().clear().apply();
        bookmarks.edit().clear().apply();
    }
}
