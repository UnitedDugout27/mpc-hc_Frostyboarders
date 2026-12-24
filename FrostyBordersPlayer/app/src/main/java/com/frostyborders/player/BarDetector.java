package com.frostyborders.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Black bars baked into a video, measured on a few sample frames - the same method
 * as FBHelper's FBDetectBars (AviSynth version):
 *  - a line (row or column) counts as bar when its average brightness is at or below
 *    the darkness threshold;
 *  - a side only counts in a frame when the bar ends in a sharp step up to the picture
 *    (dark scenes fade instead, and are ignored for that side);
 *  - frames that are black all over are skipped;
 *  - per side, the result is the biggest bar that at least `coverage` % of the clear
 *    frames have (50 also catches edges that drift on tape transfers).
 *
 * Works on brightness values 0..255 (full range, as decoded bitmaps give them).
 * Pure Java so it can be tested on any computer.
 */
public final class BarDetector {

    private final int darkness;     // full-range threshold
    private final int jump;         // how much brighter the picture must be after the bar
    private final int coverage;     // percent
    private final List<int[]> samples = new ArrayList<>();   // {l,t,r,b,w,h}; -1 = unclear

    /**
     * @param darknessVideoLevel threshold in video levels (16 = black), as in frostyborders.avs
     * @param coverage           percent of clear frames that must have the bar
     */
    public BarDetector(int darknessVideoLevel, int coverage) {
        this.darkness = threshold(darknessVideoLevel);
        this.jump = JUMP;
        this.coverage = Math.max(1, Math.min(100, coverage));
    }

    /** The step from bar to picture, full range (16 video levels). */
    static final int JUMP = Math.round(16 * 255f / 219f);

    /** Darkness in video levels -> full range (decoded frames: video level 16 -> 0, 235 -> 255). */
    static int threshold(int darknessVideoLevel) {
        return Math.max(0, Math.round((darknessVideoLevel - 16) * 255f / 219f));
    }

    /** Add one frame: brightness per pixel, row by row (w*h values, 0..255). */
    public void addFrame(int[] luma, int w, int h) {
        int[] r = scan(luma, w, h, darkness, jump);
        if (r != null) samples.add(new int[]{r[0], r[1], r[2], r[3], w, h});
    }

    public int clearFrames() { return samples.size(); }

    /** Bars as fractions of the frame {left, top, right, bottom}. All zero if unsure. */
    public float[] result() {
        float[] out = new float[4];
        if (samples.size() < 2) return out;
        for (int side = 0; side < 4; side++) {
            List<Float> vals = new ArrayList<>();
            for (int[] s : samples) {
                if (s[side] < 0) continue;
                float size = (side == 0 || side == 2) ? s[4] : s[5];
                vals.add(s[side] / size);
            }
            if (vals.size() < 2) continue;
            Float[] v = vals.toArray(new Float[0]);
            Arrays.sort(v, (a, b) -> Float.compare(b, a));            // biggest first
            int need = Math.max(1, (v.length * coverage + 99) / 100);  // ceil
            out[side] = v[need - 1];
        }
        return out;
    }

    /** One frame: {left, top, right, bottom} in pixels, -1 for an unclear side; null if black all over. */
    static int[] scan(int[] y, int w, int h, int thr, int jump) {
        double[] m = new double[Math.max(w, h)];
        for (int row = 0; row < h; row++) {
            long s = 0;
            int base = row * w;
            for (int x = 0; x < w; x++) s += y[base + x];
            m[row] = (double) s / w;
        }
        int t = 0;
        while (t < h / 2 && m[t] <= thr) t++;
        if (t >= h / 2) return null;
        int b = 0;
        while (b < h / 2 && m[h - 1 - b] <= thr) b++;
        // A side counts when the picture past the bar is clearly brighter than the bar itself (real
        // bars are flat black; a fade or dark scene has no such step). Measured against the bar, not
        // the threshold, so dark-graded scenes next to black bars still count.
        int tv = t == 0 ? 0 : (t + 1 < h && (m[t] + m[t + 1]) / 2 >= mean(m, 0, t, 1) + jump) ? t : -1;
        int bv = b == 0 ? 0 : (b + 1 < h && (m[h - 1 - b] + m[h - 2 - b]) / 2 >= mean(m, h - 1, b, -1) + jump) ? b : -1;

        int y0 = t, y1 = h - b;
        for (int x = 0; x < w; x++) {
            long s = 0;
            for (int row = y0; row < y1; row++) s += y[row * w + x];
            m[x] = y1 > y0 ? (double) s / (y1 - y0) : 0;
        }
        int l = 0;
        while (l < w / 2 && m[l] <= thr) l++;
        if (l >= w / 2) return null;
        int r = 0;
        while (r < w / 2 && m[w - 1 - r] <= thr) r++;
        int lv = l == 0 ? 0 : (l + 1 < w && (m[l] + m[l + 1]) / 2 >= mean(m, 0, l, 1) + jump) ? l : -1;
        int rv = r == 0 ? 0 : (r + 1 < w && (m[w - 1 - r] + m[w - 2 - r]) / 2 >= mean(m, w - 1, r, -1) + jump) ? r : -1;
        return new int[]{lv, tv, rv, bv};
    }

    private static double mean(double[] m, int from, int n, int step) {
        double s = 0;
        for (int i = 0; i < n; i++) s += m[from + i * step];
        return n > 0 ? s / n : 0;
    }

    /** Brightness from packed ARGB pixels (Bitmap.getPixels). */
    public static int[] lumaFromArgb(int[] argb) {
        int[] y = new int[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int c = argb[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            y[i] = (r * 77 + g * 150 + b * 29) >> 8;      // ~0.299R + 0.587G + 0.114B
        }
        return y;
    }
}
