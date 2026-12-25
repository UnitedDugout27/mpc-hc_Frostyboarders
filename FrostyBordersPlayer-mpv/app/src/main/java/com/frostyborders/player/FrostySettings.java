package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/** All settings, read from the Settings screen (res/xml/preferences.xml). */
public final class FrostySettings {
    public boolean enabled = true;     // FrostyBorders on; off = black borders
    public int style = 0;              // FrostyPlan.STYLE_*: Frosty, Clone, Clone zoomed, Gradient, Plain, Frosty2
    public int blur = 0;               // FastBlur sigma at 1080 lines; 0 = the script's own blur
    public int strip = 25;             // Frosty: % of the picture taken from each edge (the script uses 25)
    public boolean autoTone = true;    // the script's tone, grain and smoothing for the style and border side
    public int borderColor = 0x000000; // Gradient and Plain colour, 0xRRGGBB
    public int divider = 0;            // BDivider, pixels at 1080 lines
    public int dividerColor = 0x000000;
    public int brightness = 0;         // -50..50 (like FrostyBorders Bright, 0-255 scale)
    public int contrast = 100;         // %
    public int saturation = 85;        // %  (FrostyBorders' side-border default 0.85)
    public int gamma = 100;            // /100
    public int grain = 5;              // like GRAIN / AddGrainC var (0 = off)
    public boolean grainStatic = true;
    public int smoothing = 50;         // % of the previous frame kept (temporal smoothing)
    public int feather = 0;            // pixels at 1080 lines
    public int sideCrop = 0;           // SIDE_CROP %
    public int tbCrop = 0;             // TB_CROP %
    public int cropLeft, cropTop, cropRight, cropBottom;   // video pixels, every video
    public boolean barsDetect = true;
    public boolean barsScene = false;  // false: one crop for the whole video; true: scene by scene
    public int barsSamples = 12;
    public int barsSceneWait = 5;      // scene by scene: seconds a bigger bar must last before it's cropped
    public int barsDarkness = 40;      // video level (16 = black), like BB_DARKNESS
    public int barsCoverage = 50;      // %, like BB_COVERAGE
    public int seekStep = 10;          // seconds, remote/keyboard left/right
    public boolean resume = true;      // start where the video was left
    public boolean autoNext = false;   // play the next video in the folder when one ends
    public int speed = 100;            // playback speed, % (25..300)
    public boolean tapPlayPause = true; // tap = play/pause (long-press = controls); false swaps them
    public boolean gestures = true;    // swipe volume / drag seek / double-tap skip
    public boolean subsDefault = true; // subtitles on when a video starts
    public String subColor = "#FFFF00";       // subtitle text colour
    public String subFont = "sans";           // sans, serif, mono, condensed, casual, cursive, smallcaps
    public int subSize = 100;                 // % of the normal size
    public boolean subTop = true;             // top of the screen (else bottom)
    public String subEdge = "outline";        // outline, shadow, box, none
    public boolean subOverride = true;        // also restyle subtitles that carry their own styles (ASS/SSA)
    public String nightMode = NightFilter.OFF;   // night filter: off, on, schedule
    public int nightWarmth = 60;                 // 0..100: how amber
    public int nightBrightness = 70;             // 5..100: % of normal brightness
    public String nightStart = "21:00", nightEnd = "08:00";
    public String mpvOutput = MpvPlayer.OUT_GPU;
    public int doubleTapStep = 10;     // seconds
    public int swipeSeekRange = 90;    // seconds for a drag across the whole screen
    public int downscale = 0;          // 0 = off, else lines (1080, 720, 540, 480)

    public static FrostySettings load(Context ctx) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
        FrostySettings s = new FrostySettings();
        s.enabled = p.getBoolean("enabled", s.enabled);
        s.style = parse(p.getString("style", "0"));
        s.blur = p.getInt("blur", s.blur);
        s.autoTone = p.getBoolean("auto_tone", s.autoTone);
        s.borderColor = parseColor(p.getString("border_color", "#000000"));
        s.divider = p.getInt("divider", s.divider);
        s.dividerColor = parseColor(p.getString("divider_color", "#000000"));
        s.strip = p.getInt("strip", s.strip);
        s.brightness = p.getInt("brightness", s.brightness);
        s.contrast = p.getInt("contrast", s.contrast);
        s.saturation = p.getInt("saturation", s.saturation);
        s.gamma = p.getInt("gamma", s.gamma);
        s.grain = p.getInt("grain", s.grain);
        s.grainStatic = p.getBoolean("grain_static", s.grainStatic);
        s.smoothing = p.getInt("smoothing", s.smoothing);
        s.feather = p.getInt("feather", s.feather);
        s.sideCrop = parse(p.getString("side_crop", "0"));
        s.tbCrop = parse(p.getString("tb_crop", "0"));
        s.cropLeft = p.getInt("crop_left", 0);
        s.cropTop = p.getInt("crop_top", 0);
        s.cropRight = p.getInt("crop_right", 0);
        s.cropBottom = p.getInt("crop_bottom", 0);
        s.barsDetect = p.getBoolean("bars_detect", s.barsDetect);
        s.barsScene = "scene".equals(p.getString("bars_mode", "file"));
        s.barsSamples = p.getInt("bars_samples", s.barsSamples);
        s.barsDarkness = p.getInt("bars_darkness", s.barsDarkness);
        s.barsSceneWait = p.getInt("bars_scene_wait", s.barsSceneWait);
        s.barsCoverage = p.getInt("bars_coverage", s.barsCoverage);
        s.seekStep = p.getInt("seek_step", s.seekStep);
        s.resume = p.getBoolean("resume", s.resume);
        s.autoNext = p.getBoolean("auto_next", s.autoNext);
        s.speed = Math.max(25, Math.min(300, p.getInt("speed", s.speed)));
        s.tapPlayPause = !"controls".equals(p.getString("tap_action", "play_pause"));
        s.gestures = p.getBoolean("gestures", s.gestures);
        s.subsDefault = p.getBoolean("subs_default", s.subsDefault);
        s.subColor = p.getString("sub_color", s.subColor);
        s.subFont = p.getString("sub_font", s.subFont);
        s.subSize = p.getInt("sub_size", s.subSize);
        s.subTop = "top".equals(p.getString("sub_position", "top"));
        s.subEdge = p.getString("sub_edge", s.subEdge);
        s.subOverride = p.getBoolean("sub_override", s.subOverride);
        s.nightMode = p.getString("night_mode", s.nightMode);
        s.nightWarmth = p.getInt("night_warmth", s.nightWarmth);
        s.nightBrightness = p.getInt("night_brightness", s.nightBrightness);
        s.nightStart = p.getString("night_start", s.nightStart);
        s.nightEnd = p.getString("night_end", s.nightEnd);
        s.mpvOutput = p.getString("mpv_out", s.mpvOutput);
        s.doubleTapStep = p.getInt("double_tap_step", s.doubleTapStep);
        s.swipeSeekRange = p.getInt("swipe_seek_range", s.swipeSeekRange);
        s.downscale = parse(p.getString("downscale", "0"));
        return s;
    }

    private static int parse(String v) {
        try { return Integer.parseInt(v); } catch (Exception e) { return 0; }
    }

    /** "#RRGGBB" or "RRGGBB" -> 0xRRGGBB (black if it can't be read). */
    static int parseColor(String v) {
        if (v == null) return 0;
        String t = v.trim();
        if (t.startsWith("#")) t = t.substring(1);
        try { return Integer.parseInt(t, 16) & 0xFFFFFF; } catch (Exception e) { return 0; }
    }
}
