package com.frostyborders.player;

import java.util.Calendar;

/**
 * Night filter: warms (amber) and dims the picture, borders, subtitles and controls. Multiplies
 * the colours, so black stays black. Off, on, or on a daily schedule (e.g. 21:00 to 08:00).
 */
final class NightFilter {
    private NightFilter() {}

    static final String OFF = "off", ON = "on", SCHEDULE = "schedule";

    /** {r, g, b} multipliers to use now, or null when the filter isn't on right now. */
    static float[] factors(FrostySettings s, Calendar now) {
        if (!active(s, now)) return null;
        float w = Math.max(0, Math.min(100, s.nightWarmth)) / 100f;
        float b = Math.max(5, Math.min(100, s.nightBrightness)) / 100f;
        return new float[]{b, b * (1f - 0.45f * w), b * (1f - 0.82f * w)};
    }

    static boolean active(FrostySettings s, Calendar now) {
        if (ON.equals(s.nightMode)) return true;
        if (!SCHEDULE.equals(s.nightMode)) return false;
        int start = minutes(s.nightStart, 21 * 60), end = minutes(s.nightEnd, 8 * 60);
        int t = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        if (start == end) return true;
        return start < end ? t >= start && t < end : t >= start || t < end;   // across midnight
    }

    /** "21:00" or "9:30" -> minutes after midnight; fallback if it can't be read. */
    static int minutes(String hhmm, int fallback) {
        Integer m = parse(hhmm);
        return m == null ? fallback : m;
    }

    static Integer parse(String hhmm) {
        if (hhmm == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*(\\d{1,2}):(\\d{2})\\s*").matcher(hhmm);
        if (!m.matches()) return null;
        int h = Integer.parseInt(m.group(1)), min = Integer.parseInt(m.group(2));
        if (h > 23 || min > 59) return null;
        return h * 60 + min;
    }
}
