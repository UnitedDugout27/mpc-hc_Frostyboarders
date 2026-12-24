package com.frostyborders.player;

/**
 * Where the picture goes on the screen and which part of the video it shows.
 *
 * The same rules as frostyborders.avs / .vpy, without rounding to whole pixels
 * (the GPU doesn't need it):
 *   1. crop black bars (found by BarDetector) and the manual crops CL/CR/CT/CB
 *   2. SIDE_CROP: with side borders, crop the bottom only, so the borders shrink by SIDE_CROP %
 *      TB_CROP:   with top/bottom borders, crop left and right evenly, borders shrink by TB_CROP %
 *   3. fit the cropped picture in the screen; the rest is FrostyBorders.
 *
 * Pure Java (no Android classes) so it can be tested on any computer.
 */
public final class CropMath {

    /** Result: the part of the video to show (0..1, top-left origin) and where it goes on screen. */
    public static final class Layout {
        public float u0, v0, u1, v1;      // source crop, fractions of the decoded frame
        public float x, y, w, h;          // picture rectangle on screen, in screen pixels
        public boolean pillar;            // true: borders left and right; false: top and bottom
        public float border;              // border thickness on each side, screen pixels

        @Override public String toString() {
            return String.format(java.util.Locale.US, "crop u %.4f-%.4f v %.4f-%.4f  picture %.1fx%.1f at %.1f,%.1f  %s border %.1f",
                    u0, u1, v0, v1, w, h, x, y, pillar ? "side" : "top/bottom", border);
        }
    }

    private CropMath() {}

    /**
     * @param vw, vh      decoded frame size in pixels (already in display orientation)
     * @param par         pixel aspect ratio (1 for square pixels)
     * @param sw, sh      screen (view) size in pixels
     * @param cl,ct,cr,cb manual crops in video pixels
     * @param bars        black bars as fractions of the frame {left, top, right, bottom}, or null
     * @param sideCrop    SIDE_CROP percent (0..100)
     * @param tbCrop      TB_CROP percent (0..100)
     */
    public static Layout compute(int vw, int vh, float par, int sw, int sh,
                                 float cl, float ct, float cr, float cb, float[] bars,
                                 float sideCrop, float tbCrop) {
        Layout o = new Layout();
        if (vw <= 0 || vh <= 0 || sw <= 0 || sh <= 0) return fullscreen(o, sw, sh);
        if (!(par > 0)) par = 1f;
        float l = Math.abs(cl), t = Math.abs(ct), r = Math.abs(cr), b = Math.abs(cb);
        if (bars != null && bars.length >= 4) {
            l += bars[0] * vw; t += bars[1] * vh; r += bars[2] * vw; b += bars[3] * vh;
        }
        // Never crop away more than 90% of either dimension
        float maxW = vw * 0.9f, maxH = vh * 0.9f;
        if (l + r > maxW) { float k = maxW / (l + r); l *= k; r *= k; }
        if (t + b > maxH) { float k = maxH / (t + b); t *= k; b *= k; }

        double screenDar = (double) sw / sh;
        double cropW = vw - l - r, cropH = vh - t - b;
        double croppedDar = cropW * par / cropH;

        double p = clamp(sideCrop, 0, 100) / 100.0;
        if (screenDar > croppedDar && p > 0) {
            // Side borders: crop the bottom only, borders shrink by SIDE_CROP %
            double want = p * screenDar + (1 - p) * croppedDar;
            double extra = cropH - cropW * par / want;
            b += (float) Math.max(0, Math.min(extra, cropH * 0.9));
        }
        double q = clamp(tbCrop, 0, 100) / 100.0;
        if (screenDar < croppedDar && q > 0) {
            // Top/bottom borders: crop left and right evenly, borders shrink by TB_CROP %
            double want = 1.0 / (q / screenDar + (1 - q) / croppedDar);
            double extra = Math.max(0, Math.min(cropW - cropH * want / par, cropW * 0.9));
            l += (float) (extra / 2); r += (float) (extra / 2);
        }
        cropW = vw - l - r; cropH = vh - t - b;
        croppedDar = cropW * par / cropH;

        o.u0 = l / vw; o.u1 = 1f - r / vw;
        o.v0 = t / vh; o.v1 = 1f - b / vh;
        o.pillar = screenDar >= croppedDar;
        if (o.pillar) {
            o.h = sh; o.w = (float) (sh * croppedDar);
            o.x = (sw - o.w) / 2f; o.y = 0;
            o.border = o.x;
        } else {
            o.w = sw; o.h = (float) (sw / croppedDar);
            o.x = 0; o.y = (sh - o.h) / 2f;
            o.border = o.y;
        }
        return o;
    }

    private static Layout fullscreen(Layout o, int sw, int sh) {
        o.u0 = 0; o.v0 = 0; o.u1 = 1; o.v1 = 1;
        o.x = 0; o.y = 0; o.w = Math.max(sw, 1); o.h = Math.max(sh, 1);
        o.pillar = true; o.border = 0;
        return o;
    }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
}
