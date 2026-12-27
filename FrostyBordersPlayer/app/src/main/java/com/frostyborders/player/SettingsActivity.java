package com.frostyborders.player;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

/** Settings screen (res/xml/preferences.xml). The player picks up changes when you return. */
public class SettingsActivity extends AppCompatActivity {
    static final String FROM_PLAYER = "from_player";

    /**
     * Greyed-out rows show no highlight, so the remote seemed stuck on them: whenever up/down lands
     * on one, keep going the same way to the next row that can be used (or stay put if there's none).
     */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int k = e.getKeyCode();
        if (e.getAction() != android.view.KeyEvent.ACTION_DOWN
                || (k != android.view.KeyEvent.KEYCODE_DPAD_DOWN && k != android.view.KeyEvent.KEYCODE_DPAD_UP))
            return super.dispatchKeyEvent(e);
        android.view.View before = getCurrentFocus();
        boolean handled = super.dispatchKeyEvent(e);
        int dir = k == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? android.view.View.FOCUS_DOWN : android.view.View.FOCUS_UP;
        android.view.View f = getCurrentFocus();
        for (int n = 0; n < 40 && f != null && isGreyed(f); n++) {
            android.view.View next = f.focusSearch(dir);
            if (next == null || next == f) break;
            next.requestFocus();
            f = next;
        }
        if (f != null && isGreyed(f) && before != null && !isGreyed(before)) before.requestFocus();  // nothing usable that way
        return handled;
    }

    /** True if the view is inside a settings row that's greyed out. */
    private static boolean isGreyed(android.view.View v) {
        android.view.View row = v;
        while (row.getParent() instanceof android.view.View
                && !(row.getParent() instanceof androidx.recyclerview.widget.RecyclerView))
            row = (android.view.View) row.getParent();
        return row.getParent() instanceof androidx.recyclerview.widget.RecyclerView && !row.isEnabled();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.settings);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new SettingsFragment())
                    .commit();
        }
    }

    public static class SettingsFragment extends PreferenceFragmentCompat {
        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            setPreferencesFromResource(R.xml.preferences, rootKey);
            setupProfiles();
            for (String key : new String[]{"border_color", "divider_color"}) {
                androidx.preference.EditTextPreference color = findPreference(key);
                if (color != null) {
                    color.setOnPreferenceChangeListener((pref, value) -> {
                        String v = String.valueOf(value).trim();
                        if (!v.matches("#?[0-9a-fA-F]{6}")) {
                            toast("Type the colour as #RRGGBB, for example #008080.");
                            return false;
                        }
                        String norm = "#" + v.replace("#", "").toUpperCase(java.util.Locale.ROOT);
                        if (!norm.equals(v)) {                   // store it tidied, and show that
                            ((androidx.preference.EditTextPreference) pref).setText(norm);
                            return false;
                        }
                        return true;
                    });
                }
            }
            Preference gpu = findPreference("gpu_buffers_info");
            if (gpu != null) {
                String b = getPreferenceManager().getSharedPreferences().getString("gpu_buffers", "");
                if ("16".equals(b)) gpu.setSummary("16-bit: this device's GPU blurs the borders at full precision.");
                else if ("8p".equals(b)) gpu.setSummary("8-bit buffers, packed: this device's GPU can't blur in 16-bit "
                        + "buffers, so brightness is split over two 8-bit channels for about 16-bit precision.");
                else if ("8".equals(b)) gpu.setSummary("8-bit: this device's GPU can't blur at 16-bit, so the borders use "
                        + "an 8-bit-friendly blur and dithering to stay smooth.");
            }
            for (String key : new String[]{"night_start", "night_end"}) {
                androidx.preference.EditTextPreference time = findPreference(key);
                if (time == null) continue;
                time.setOnPreferenceChangeListener((pref, value) -> {
                    Integer m = NightFilter.parse(String.valueOf(value));
                    if (m == null) { toast("Type the time as HH:MM in 24-hour time, for example 21:00."); return false; }
                    String norm = String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60);
                    if (!norm.equals(String.valueOf(value))) {
                        ((androidx.preference.EditTextPreference) pref).setText(norm);
                        return false;
                    }
                    return true;
                });
            }
            Preference about = findPreference("about_version");
            if (about != null) {
                try {
                    about.setSummary(requireContext().getPackageManager()
                            .getPackageInfo(requireContext().getPackageName(), 0).versionName);
                } catch (Exception ignored) { }
            }
            Preference recheck = findPreference("bars_recheck");
            if (recheck != null) {
                recheck.setOnPreferenceClickListener(p -> {
                    if (requireActivity().getIntent().getBooleanExtra(FROM_PLAYER, false)) {
                        getPreferenceManager().getSharedPreferences().edit().putBoolean("bars_recheck_pending", true).apply();
                        requireActivity().finish();    // back to the video, which rechecks its frame
                    } else {
                        toast("Open a video and pause on a scene first, then use this from the player's settings.");
                    }
                    return true;
                });
            }
            Preference forget = findPreference("clear_memory");
            if (forget != null) {
                forget.setOnPreferenceClickListener(p -> {
                    new PlaybackMemory(requireContext()).clearAll();
                    android.widget.Toast.makeText(requireContext(), "Saved positions, bookmarks and watched marks cleared.",
                            android.widget.Toast.LENGTH_SHORT).show();
                    return true;
                });
            }
            Preference reset = findPreference("reset");
            if (reset != null) {
                reset.setOnPreferenceClickListener(p -> {
                    PreferenceManager.getDefaultSharedPreferences(requireContext()).edit().clear().apply();
                    PreferenceManager.setDefaultValues(requireContext(), R.xml.preferences, true);
                    // rebuild the screen so every slider shows its default again
                    rebuild();
                    return true;
                });
            }
        }

        private void rebuild() {
            setPreferenceScreen(null);
            onCreatePreferences(null, null);
        }

        /** After the dialog that called us has finished. */
        private void postRebuild() {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (isAdded()) rebuild();
            });
        }

        private void toast(String text) {
            android.widget.Toast.makeText(requireContext(), text, android.widget.Toast.LENGTH_SHORT).show();
        }

        /** Profiles: load (templates and saved), save as, delete. */
        private void setupProfiles() {
            android.content.Context ctx = requireContext();
            androidx.preference.ListPreference pick = findPreference("profile_pick");
            if (pick != null) {
                java.util.List<String> names = FrostyProfiles.displayNames(ctx);
                String[] values = new String[names.size()];
                for (int i = 0; i < values.length; i++) values[i] = String.valueOf(i);
                pick.setEntries(names.toArray(new String[0]));
                pick.setEntryValues(values);
                int active = FrostyProfiles.activeIndex(ctx);
                pick.setValue(active >= 0 ? String.valueOf(active) : null);
                pick.setSummary(active >= 0 ? "Now: " + names.get(active)
                        : "Templates change only the look; your saved profiles restore everything.");
                pick.setOnPreferenceChangeListener((pref, value) -> {
                    int index = Integer.parseInt(String.valueOf(value));
                    FrostyProfiles.apply(ctx, index);
                    toast("Loaded " + FrostyProfiles.name(ctx, index));
                    postRebuild();                              // show the new values
                    return false;
                });
            }
            androidx.preference.EditTextPreference save = findPreference("profile_save");
            if (save != null) {
                save.setText(FrostyProfiles.activeIndex(ctx) >= FrostyProfiles.templateCount()
                        ? FrostyProfiles.activeName(ctx) : "");
                save.setOnPreferenceChangeListener((pref, value) -> {
                    String name = String.valueOf(value).trim();
                    if (FrostyProfiles.saveCurrent(ctx, name)) {
                        toast("Saved profile \"" + name + "\"");
                        postRebuild();
                    } else {
                        toast("Type a new name. Templates can't be changed.");
                    }
                    return false;
                });
            }
            androidx.preference.ListPreference del = findPreference("profile_delete");
            if (del != null) {
                java.util.List<String> saved = FrostyProfiles.savedNames(ctx);
                del.setEnabled(!saved.isEmpty());
                del.setSummary(saved.isEmpty() ? "No saved profiles yet" : saved.size() + " saved");
                del.setEntries(saved.toArray(new String[0]));
                del.setEntryValues(saved.toArray(new String[0]));
                del.setOnPreferenceChangeListener((pref, value) -> {
                    FrostyProfiles.delete(ctx, String.valueOf(value));
                    toast("Deleted " + value);
                    postRebuild();
                    return false;
                });
            }
        }
    }
}
