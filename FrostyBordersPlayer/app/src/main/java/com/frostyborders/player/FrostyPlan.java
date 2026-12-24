package com.frostyborders.player;

/**
 * How one frame's border is made, worked out from the settings and the layout: the FrostyBorders
 * script's steps and numbers, turned to the screen. Pure maths (no GL), so it can be tested.
 * The same as FrostyBorders.cpp (Prepare / EffectiveTone) in the Windows player.
 */
final class FrostyPlan {
    static final int STYLE_FROSTY = 0, STYLE_CLONE = 1, STYLE_CLONE_ZOOM = 2, STYLE_GRADIENT = 3,
            STYLE_PLAIN = 4, STYLE_FROSTY2 = 5, STYLE_COUNT = 6;

    // Tone actually used: the settings, or the script's defaults for this style and border side
    float bright, cont = 1, sat = 1, gamma = 1;   // Tweak (bright on the 0-255 scale), Levels gamma
    float grainVar;                               // AddGrainC var
    float keep;                                   // temporal smoothing kept per frame
    float blend;                                  // Frosty: opacity of the other side, flipped

    int style;                                    // the style drawn (unknown values -> Frosty)
    boolean needsBuffer;                          // Frosty and Clone blur clips; Gradient and Plain don't
    boolean clone;
    int bw, bh;                                   // buffer size
    float a0, a1, b0, b1;                         // the two clips, as picture fractions on the border axis
    float fpA, fpB, fpOther;                      // one buffer texel, in picture fractions
    float rX, rY;                                 // FastBlur box radius per pass, buffer texels
    float cloneA, cloneB;                         // clone clip widths, screen px
    float cloneGA, cloneGB;                       // the clips held (wider than cloneA/B with feather)
    float zoom = 1;                               // Clone=3 enlargement
    float divider;                                // BDivider, screen px
    float feather;                                // screen px
    boolean hd;                                   // BT.709 (else BT.601)

    static final double TEXELS_PER_SIGMA = 12.0;
    static final double MAX_RADIUS = 13.99;           // box.frag reads 14 texels each side

    static boolean isFrosty(int st) { return st == STYLE_FROSTY || st == STYLE_FROSTY2; }
    static boolean isClone(int st) { return st == STYLE_CLONE || st == STYLE_CLONE_ZOOM; }

    /** FastBlur's conversion of a Gaussian sigma into a box radius for n box passes. */
    static double sigmaToBoxRadius(double s, int iterations) {
        double q = s * s / iterations;
        int l = (int) Math.floor((Math.sqrt(12 * q + 1) - 1) * 0.5);
        double a = (2 * l + 1) * (l * (l + 1) - 3 * q) / (6 * (q - (l + 1) * (l + 1)));
        return l + a;
    }

    /**
     * @param sw, sh screen size; px, py, pw, ph picture rectangle on screen; pillar side borders;
     * @param videoLines height of the shown video (for BT.709 vs BT.601)
     */
    static FrostyPlan make(FrostySettings s, int sw, int sh, float px, float py, float pw, float ph,
                           boolean pillar, int videoLines) {
        FrostyPlan p = new FrostyPlan();
        int st = (s.style >= 0 && s.style < STYLE_COUNT) ? s.style : STYLE_FROSTY;
        boolean frosty = isFrosty(st), clone = isClone(st);
        boolean gradient = st == STYLE_GRADIENT, plain = st == STYLE_PLAIN;
        p.style = st;
        float scale = Math.min(sw, sh) / 1080f;
        p.hd = videoLines >= 600;
        p.divider = Math.max(0, s.divider) * scale;
        p.feather = Math.max(0, s.feather) * scale;
        p.zoom = st == STYLE_CLONE_ZOOM ? 1.618f : 1f;
        p.blend = frosty ? (pillar ? 0.2f : 0.1f) : 0f;
        if (s.autoTone) {
            boolean neutral = pillar || frosty || gradient || plain;
            p.bright = neutral ? 0f : -20f;
            p.cont = neutral ? 1f : 0.66f;
            p.sat = (gradient || plain) ? 1f : pillar ? 0.85f : 0.66f;
            p.gamma = (frosty && !pillar) ? 0.5f : 1f;
            p.grainVar = clone ? 2.5f : plain ? 0f : 5f;
            int tsoft = frosty ? 5 : st == STYLE_CLONE_ZOOM ? 1 : 0;
            p.keep = tsoft / (tsoft + 1f);          // an average over 2r+1 frames, as a running blend
        } else {
            p.bright = s.brightness;
            p.cont = s.contrast / 100f;
            p.sat = s.saturation / 100f;
            p.gamma = Math.max(0.05f, s.gamma / 100f);
            p.grainVar = Math.max(0, s.grain);
            p.keep = Math.max(0f, Math.min(0.9f, s.smoothing / 100f));
        }
        p.needsBuffer = frosty || clone;
        p.clone = clone;
        if (!p.needsBuffer) return p;

        // "across" is the border axis (x for side borders), "along" the other one
        double picAcross = pillar ? pw : ph, picAlong = pillar ? ph : pw;
        double scrAcross = pillar ? sw : sh;
        double borderA = Math.max(0, (pillar ? px : py) - p.divider);
        double borderB = Math.max(0, scrAcross - (pillar ? px + pw : py + ph) - p.divider);
        double userBlur = s.blur * (pillar ? ph / 1080.0 : pw / 1920.0);

        double sigAcross, sigAlong, extent;
        if (frosty) {
            // StackHorizontal(left quarter, right quarter).FastBlur(FrostyCrop / 16, y_blur = height / 10)
            double q = Math.max(0.05, Math.min(0.5, s.strip / 100.0));
            p.a0 = 0; p.a1 = (float) q; p.b0 = (float) (1 - q); p.b1 = 1;
            double crop = picAcross * (1 - q);
            sigAcross = s.blur > 0 ? userBlur : crop / (st == STYLE_FROSTY2 ? 4.0 : 16.0);
            sigAlong = picAlong / 10.0;
            extent = q * picAcross;
        } else {
            // The picture's edge, as wide as the border (at most half the picture), FastBlur(size / 75 or / 25)
            double wA = Math.min(borderA, picAcross / 2), wB = Math.min(borderB, picAcross / 2);
            // With Feather the clip runs on 3 x Feather past the border's inner edge, so the feather can
            // carry the border's own picture on into the video (no seam) while it fades out
            double feather = p.feather > 0 ? Math.min(p.feather, picAcross / 6.0) : 0.0;
            double gA = Math.min(picAcross / 2, wA + 3.0 * feather);
            double gB = Math.min(picAcross / 2, wB + 3.0 * feather);
            p.a0 = 0; p.a1 = (float) (gA / picAcross); p.b0 = (float) (1 - gB / picAcross); p.b1 = 1;
            double sigma = s.blur > 0 ? userBlur : picAlong / (st == STYLE_CLONE_ZOOM ? 25.0 : 75.0);
            if (st == STYLE_CLONE_ZOOM) {
                // Clone=3 blurs after enlarging the clip: the same blur before it is smaller
                double wMax = Math.max(wA, wB), bMax = Math.max(borderA, borderB);
                double R = (wMax >= bMax) ? 1.618 : bMax / Math.max(wMax, 1.0);
                sigma /= R;
            }
            sigAcross = sigAlong = sigma;
            extent = Math.max(Math.max(gA, gB), 1.0);
            p.cloneA = (float) wA;
            p.cloneB = (float) wB;
            p.cloneGA = (float) gA;
            p.cloneGB = (float) gB;
        }

        // Buffer: about 12 texels per sigma (fine enough that the edges behave like FastBlur's),
        // so each box pass stays within its 29 taps
        double texAcross = Math.max(1.0, sigAcross / TEXELS_PER_SIGMA), texAlong = Math.max(1.0, sigAlong / TEXELS_PER_SIGMA);
        int nAcross = 2 * Math.max(4, Math.min(1024, (int) Math.round(extent / texAcross)));
        int nAlong = Math.max(8, Math.min(2048, (int) Math.round(picAlong / texAlong)));
        p.bw = pillar ? nAcross : nAlong;
        p.bh = pillar ? nAlong : nAcross;
        double half = nAcross / 2.0;
        p.fpA = (float) ((p.a1 - p.a0) / half);
        p.fpB = (float) ((p.b1 - p.b0) / half);
        p.fpOther = (float) (1.0 / nAlong);
        double sigTexAcross = sigAcross / (extent / half);
        double sigTexAlong = sigAlong / (picAlong / nAlong);
        double rAcross = sigTexAcross > 0.05 ? sigmaToBoxRadius(sigTexAcross, 3) : 0;
        double rAlong = sigTexAlong > 0.05 ? sigmaToBoxRadius(sigTexAlong, 3) : 0;
        p.rX = (float) Math.min(MAX_RADIUS, Math.max(0, pillar ? rAcross : rAlong));
        p.rY = (float) Math.min(MAX_RADIUS, Math.max(0, pillar ? rAlong : rAcross));
        return p;
    }
}
