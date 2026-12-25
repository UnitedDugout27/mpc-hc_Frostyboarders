package com.frostyborders.player;

/**
 * Scene-by-scene black bars: follows each frame's measurement (BarDetector.scan) and moves the
 * crop only when the picture agrees long enough.
 *  - Cropping more: the bigger bar must be measured steadily (within the noise) for the wait time
 *    (Settings > Black bars > Scene by scene: wait before cropping). Paused time doesn't count.
 *  - Cropping less (picture where the crop is): 2 samples in a row, so picture is never hidden for long.
 * Unclear sides and black frames keep the crop, and a bar being timed, as they are.
 *
 * Pure Java so it can be tested on any computer.
 */
public final class BarFollower {
    private static final float TOL = 0.006f;     // 0.6% of the frame: measuring noise
    private static final int SHRINK_N = 2, KEEP = 6;
    private static final long MAX_STEP_MS = 400; // longer gaps between samples (paused, seeking) don't count

    private final float[] cur = new float[4];
    private final float[][] hist = new float[4][KEEP];   // newest first
    private final int[] count = new int[4];
    // a bigger bar being timed, per side
    private final float[] candLo = new float[4], candHi = new float[4];
    private final long[] candMs = new long[4];
    private final int[] candN = new int[4];
    private final long[] lastNow = new long[4];

    public void reset() {
        for (int i = 0; i < 4; i++) { cur[i] = 0; count[i] = 0; candN[i] = 0; lastNow[i] = 0; }
    }

    /** Current crop as fractions {left, top, right, bottom} (a copy). */
    public float[] bars() { return cur.clone(); }

    /** side: one frame's scan in pixels (-1 = unclear); w, h: the frame size; nowMs: a clock;
     *  waitMs: how long a bigger bar must stay before it's cropped. True if the crop changed. */
    public boolean add(int[] side, int w, int h, long nowMs, long waitMs) {
        boolean changed = false;
        for (int i = 0; i < 4; i++) {
            if (side[i] < 0) continue;
            long step = lastNow[i] == 0 ? 0 : Math.max(0, Math.min(MAX_STEP_MS, nowMs - lastNow[i]));
            lastNow[i] = nowMs;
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
                if (all) { cur[i] = hi - lo <= 2 * TOL ? hi : lo; candN[i] = 0; changed = true; continue; }
            }
            // A bigger bar: time it while it stays the same (within the noise), crop when it has
            // lasted the wait time, to the biggest measurement in that run
            if (v > cur[i] + 1e-4f && v >= cur[i] - TOL) {
                if (candN[i] > 0 && Math.max(candHi[i], v) - Math.min(candLo[i], v) <= 2 * TOL) {
                    candLo[i] = Math.min(candLo[i], v);
                    candHi[i] = Math.max(candHi[i], v);
                    candMs[i] += step;
                    candN[i]++;
                } else {                       // a different bar: start timing again
                    candLo[i] = candHi[i] = v;
                    candMs[i] = 0;
                    candN[i] = 1;
                }
                if (candN[i] >= 2 && candMs[i] >= waitMs) {
                    cur[i] = candHi[i];
                    candN[i] = 0;
                    changed = true;
                }
            } else {
                candN[i] = 0;                  // bar back to the crop's size: nothing to time
            }
        }
        return changed;
    }
}
