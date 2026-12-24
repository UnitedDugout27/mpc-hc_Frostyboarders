package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Remembers where each video was left, and its bookmarks. Kept on the device in app storage. */
final class PlaybackMemory {
    private final SharedPreferences positions, bookmarks;

    PlaybackMemory(Context ctx) {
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

    void clearAll() {
        positions.edit().clear().apply();
        bookmarks.edit().clear().apply();
    }
}
