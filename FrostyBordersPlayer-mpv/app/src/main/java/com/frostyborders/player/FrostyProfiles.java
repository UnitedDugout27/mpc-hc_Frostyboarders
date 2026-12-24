package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * FrostyBorders profiles: the built-in templates (looks from the FrostyBorders script's options)
 * followed by the user's own saved profiles, as one list. A template changes only how the borders
 * look; a saved profile restores every FrostyBorders setting. The same templates as the Windows player.
 * Saved profiles live in their own file, so "Reset all settings" keeps them.
 */
final class FrostyProfiles {
    private FrostyProfiles() {}

    private static final String FILE = "frosty_profiles";
    private static final String ACTIVE = "\u0000active";   // can't clash with a profile name

    /** Settings (preference keys) a template sets: the look only. */
    private static final String[][] TEMPLATES = {
            {"Frosty (default)", "style=s:0;blur=i:0;strip=i:25;feather=i:0;divider=i:0;auto_tone=b:1"},
            {"Frosty, heavy blur (Frosty2)", "style=s:5;blur=i:0;strip=i:25;feather=i:0;divider=i:0;auto_tone=b:1"},
            {"Frosty, feathered (Feather=24)", "style=s:0;blur=i:0;strip=i:25;feather=i:55;divider=i:0;auto_tone=b:1"},
            {"Frosty with divider (BDivider=2)", "style=s:0;blur=i:0;strip=i:25;feather=i:0;divider=i:5;divider_color=s:#000000;auto_tone=b:1"},
            {"Clone borders (Clone=1)", "style=s:1;blur=i:0;feather=i:0;divider=i:0;auto_tone=b:1"},
            {"Clone borders, zoomed (Clone=3)", "style=s:2;blur=i:0;feather=i:0;divider=i:0;auto_tone=b:1"},
            {"Clone borders with divider (Clone=3, BDivider=2)", "style=s:2;blur=i:0;feather=i:0;divider=i:5;divider_color=s:#000000;auto_tone=b:1"},
            {"Colour gradient (FrostyGradient)", "style=s:3;border_color=s:#008080;feather=i:0;divider=i:0;auto_tone=b:1"},
            {"Plain black (Plain)", "style=s:4;border_color=s:#000000;feather=i:0;divider=i:0;auto_tone=b:1"},
    };

    /** Every FrostyBorders setting a saved profile keeps. */
    private static final String[] PROFILE_KEYS = {
            "enabled", "style", "blur", "strip", "feather", "divider", "divider_color", "border_color",
            "auto_tone", "brightness", "contrast", "saturation", "gamma", "grain", "smoothing", "grain_static",
            "side_crop", "tb_crop", "crop_left", "crop_top", "crop_right", "crop_bottom",
            "bars_detect", "bars_mode", "bars_samples", "bars_darkness", "bars_coverage",
    };

    static int templateCount() { return TEMPLATES.length; }

    private static SharedPreferences store(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** Saved profile names, sorted. */
    static List<String> savedNames(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String k : store(ctx).getAll().keySet()) if (!k.equals(ACTIVE)) out.add(k);
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** Templates first ("Template: ..."), then saved profiles. */
    static List<String> displayNames(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String[] t : TEMPLATES) out.add("Template: " + t[0]);
        out.addAll(savedNames(ctx));
        return out;
    }

    static int count(Context ctx) { return TEMPLATES.length + savedNames(ctx).size(); }

    static String name(Context ctx, int index) {
        if (index < TEMPLATES.length) return TEMPLATES[index][0];
        List<String> saved = savedNames(ctx);
        int u = index - TEMPLATES.length;
        return u < saved.size() ? saved.get(u) : "";
    }

    static String activeName(Context ctx) { return store(ctx).getString(ACTIVE, ""); }

    static int activeIndex(Context ctx) {
        String a = activeName(ctx);
        if (a.isEmpty()) return -1;
        for (int i = 0; i < count(ctx); i++) if (name(ctx, i).equalsIgnoreCase(a)) return i;
        return -1;
    }

    /** Applies a profile (index into displayNames) to the settings. */
    static void apply(Context ctx, int index) {
        String values;
        if (index < TEMPLATES.length) {
            values = TEMPLATES[index][1];
        } else {
            values = store(ctx).getString(name(ctx, index), "");
        }
        SharedPreferences.Editor e = PreferenceManager.getDefaultSharedPreferences(ctx).edit();
        for (String part : values.split(";")) {
            int eq = part.indexOf('='), colon = part.indexOf(':', eq + 1);
            if (eq <= 0 || colon < 0) continue;
            String key = part.substring(0, eq), type = part.substring(eq + 1, colon), v = part.substring(colon + 1);
            try {
                switch (type) {
                    case "b": e.putBoolean(key, "1".equals(v)); break;
                    case "i": e.putInt(key, Integer.parseInt(v)); break;
                    default: e.putString(key, v); break;
                }
            } catch (NumberFormatException ignored) { }
        }
        e.apply();
        store(ctx).edit().putString(ACTIVE, name(ctx, index)).apply();
    }

    /** Saves the current FrostyBorders settings under a name. False for an empty or template name. */
    static boolean saveCurrent(Context ctx, String rawName) {
        String n = rawName == null ? "" : rawName.trim();
        if (n.isEmpty() || n.toLowerCase(Locale.ROOT).startsWith("template:")) return false;
        for (String[] t : TEMPLATES) if (t[0].equalsIgnoreCase(n)) return false;
        Map<String, ?> all = PreferenceManager.getDefaultSharedPreferences(ctx).getAll();
        StringBuilder sb = new StringBuilder();
        for (String k : PROFILE_KEYS) {
            Object v = all.get(k);
            if (v == null) continue;
            String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : "s";
            String val = v instanceof Boolean ? (((Boolean) v) ? "1" : "0") : String.valueOf(v);
            if (sb.length() > 0) sb.append(';');
            sb.append(k).append('=').append(type).append(':').append(val);
        }
        // Replace a saved profile of the same name (any case)
        SharedPreferences.Editor e = store(ctx).edit();
        for (String old : savedNames(ctx)) if (old.equalsIgnoreCase(n)) e.remove(old);
        e.putString(n, sb.toString()).putString(ACTIVE, n).apply();
        return true;
    }

    static void delete(Context ctx, String savedName) {
        SharedPreferences s = store(ctx);
        SharedPreferences.Editor e = s.edit().remove(savedName);
        if (savedName.equalsIgnoreCase(s.getString(ACTIVE, ""))) e.remove(ACTIVE);
        e.apply();
    }

    /** The next profile: through the saved ones, or the templates when none are saved. */
    static int next(Context ctx) {
        int total = count(ctx);
        int first = total > TEMPLATES.length ? TEMPLATES.length : 0;
        int n = total - first;
        int active = activeIndex(ctx);
        return active >= first ? first + (active - first + 1) % n : first;
    }
}
