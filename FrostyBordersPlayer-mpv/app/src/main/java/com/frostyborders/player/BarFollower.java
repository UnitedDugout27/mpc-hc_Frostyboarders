package com.frostyborders.player;

/**
 * Scene-by-scene black bars: follows each frame's measurement (BarDetector.scan) and moves the
 * crop only when the picture agrees for a moment. Cropping more needs 4 matching samples in a
 * row; cropping less (picture where the crop is) needs 2, so picture is never hidden for long.
 * Unclear sides and black frames keep the crop as it is. Same rules as the Windows player.
 *
 * Pure Java so it can be tested on any computer.
 */
public final class BarFollower {
    private static final float TOL = 0.006f;     // 0.6% of the frame: measuring noise
    private static final int GROW_N = 4, SHRINK_N = 2, KEEP = 6;

    private final float[] cur = new float[4];
    private final float[][] hist = new float[4][KEEP];   // newest first
    private final int[] count = new int[4];

    public void reset() {
        for (int i = 0; i < 4; i++) { cur[i] = 0; count[i] = 0; }
    }

    /** Current crop as fractions {left, top, right, bottom} (a copy). */
    public float[] bars() { return cur.clone(); }

    /** side: one frame's scan in pixels (-1 = unclear); w, h: the frame size. True if the crop changed. */
    public boolean add(int[] side, int w, int h) {
        boolean changed = false;
        for (int i = 0; i < 4; i++) {
            if (side[i] < 0) continue;
            float v = side[i] / (float) ((i == 0 || i == 2) ? w : h);
            System.arraycopy(hist[i], 0, hist[i], 1, KEEP - 1);
            hist[i][0] = v;
            count[i] = Math.min(KEEP, count[i] + 1);

            // Picture showing where the crop is: crop less, soon (to the bigger of the two when
            // they agree, so no thin black line is left; else to the smaller)
            if (count[i] >= SHRINK_N) {
                boolean all = true;
                float lo = 1, hi = 0;
                for (int k = 0; k < SHRINK_N; k++) {
                    all &= hist[i][k] < cur[i] - TOL;
                    lo = Math.min(lo, hist[i][k]);
                    hi = Math.max(hi, hist[i][k]);
                }
                if (all) { cur[i] = hi - lo <= 2 * TOL ? hi : lo; changed = true; continue; }
            }
            // Bars that stay: crop to the biggest of the matching samples. Bigger by more than the
            // noise is a new scene; bigger by less just trims the last line of bar.
            if (count[i] >= GROW_N) {
                float lo = 1, hi = 0;
                for (int k = 0; k < GROW_N; k++) {
                    lo = Math.min(lo, hist[i][k]);
                    hi = Math.max(hi, hist[i][k]);
                }
                boolean agree = hi - lo <= 2 * TOL;
                if (agree && lo >= cur[i] - TOL && hi > cur[i] + 1e-4f) { cur[i] = hi; changed = true; }
            }
        }
        return changed;
    }
}
