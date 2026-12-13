/*
 * (C) 2026 see Authors.txt
 *
 * This file is part of MPC-HC.
 *
 * MPC-HC is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * MPC-HC is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

#include "stdafx.h"
#include "FrostyBorders.h"
#include "PixelShaderCompiler.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace FrostyBorders
{
    // The FrostyBorders script, on the GPU. The constants each shader reads are listed in it.
    static const char* const SHADER_SRC = R"(
sampler s0 : register(s0);
sampler s1 : register(s1);
float4 cScreen  : register(c0);   // window w, h, 1/w, 1/h
float4 cPic     : register(c1);   // picture rectangle in the window: x, y, w, h
float4 cCrop    : register(c2);   // shown part of the video, texture coordinates: u0, v0, u1, v1
float4 cMisc    : register(c3);   // pillar (1 = side borders), unused, temporal keep, grain seed
float4 cTone    : register(c4);   // Tweak bright (0..1 scale), cont, sat; Levels gamma
float4 cGrain   : register(c5);   // grain std (0..1 scale), matrix (1 = BT.709, 0 = BT.601)
float4 cFeather : register(c6);   // feather px, Blend (opacity of the other side, flipped)
float4 cStyle   : register(c7);   // style, divider px, clone zoom
float4 cColor   : register(c8);   // border colour (Gradient, Plain)
float4 cDivColor: register(c9);   // divider colour
float4 cRegion  : register(c10);  // the two stacked clips, as picture fractions on the border axis: A0, A1, B0, B1
float4 cGather  : register(c11);  // one buffer texel, in picture fractions: A along, B along, other axis
float4 cBox     : register(c12);  // box blur pass: step u, step v, radius (whole), radius (fraction)
float4 cBoxLim  : register(c13);  // buffer texel u, v; 1 = the two clips are separate (Clone)
float4 cClone   : register(c14);  // clone clip widths (window px): unused, A, B

static const float Y16 = 16.0 / 255.0;
static const float C128 = 128.0 / 255.0;

float3 Kc()
{
    return cGrain.y > 0.5 ? float3(0.2126, 0.7152, 0.0722) : float3(0.299, 0.587, 0.114);
}

// Full-range RGB <-> limited-range Y'CbCr (code values / 255), as the script's YUV video is
float3 toYcc(float3 rgb)
{
    float3 k = Kc();
    float y = dot(rgb, k);
    float cb = (rgb.b - y) / (2.0 * (1.0 - k.z));
    float cr = (rgb.r - y) / (2.0 * (1.0 - k.x));
    return float3(Y16 + y * (219.0 / 255.0), C128 + cb * (224.0 / 255.0), C128 + cr * (224.0 / 255.0));
}

float3 toRgb(float3 ycc)
{
    float3 k = Kc();
    float y = (ycc.x - Y16) * (255.0 / 219.0);
    float cb = (ycc.y - C128) * (255.0 / 224.0);
    float cr = (ycc.z - C128) * (255.0 / 224.0);
    float r = y + 2.0 * (1.0 - k.x) * cr;
    float b = y + 2.0 * (1.0 - k.z) * cb;
    float g = (y - k.x * r - k.z * b) / k.y;
    return saturate(float3(r, g, b));
}

// Pass 1: the two clips the script blurs, side by side (top and bottom for letterbox):
// Frosty: the outer quarter of the picture at each edge; Clone: the picture's edge, as wide
// as the border. Stored as FastBlur works on them: luma squared (its gamma), chroma linear.
float4 main_gather(float2 t : TEXCOORD0) : COLOR
{
    bool pillar = cMisc.x > 0.5;
    float along = pillar ? t.x : t.y;
    bool second = along >= 0.5;
    float local = second ? (along - 0.5) * 2.0 : along * 2.0;
    float pos = lerp(second ? cRegion.z : cRegion.x, second ? cRegion.w : cRegion.y, local);
    float other = pillar ? t.y : t.x;
    float fpA = second ? cGather.y : cGather.x;
    float fpO = cGather.z;
    float3 acc = 0;
    [unroll] for (int i = 0; i < 4; i++) {
        [unroll] for (int j = 0; j < 4; j++) {
            float a = pos + ((float)i - 1.5) * 0.25 * fpA;
            float o = other + ((float)j - 1.5) * 0.25 * fpO;
            float2 pf = saturate(pillar ? float2(a, o) : float2(o, a));
            float3 ycc = toYcc(tex2D(s0, lerp(cCrop.xy, cCrop.zw, pf)).rgb);
            acc += float3(ycc.x * ycc.x, ycc.y, ycc.z);
        }
    }
    return float4(acc / 16.0, 1.0);
}

// Pass 2: one box blur pass of FastBlur (3 iterations, each horizontal then vertical, make an
// approximate Gaussian). Box radius r = whole + fraction; edges repeat the edge pixel.
float4 main_box(float2 t : TEXCOORD0) : COLOR
{
    float2 st = cBox.xy;
    float l = cBox.z;
    float a = cBox.w;
    float2 lo = 0.5 * cBoxLim.xy;
    float2 hi = 1.0 - 0.5 * cBoxLim.xy;
    if (cBoxLim.z > 0.5) {                  // Clone: each clip is blurred on its own
        if (cMisc.x > 0.5) {
            if (t.x < 0.5) { hi.x = 0.5 - 0.5 * cBoxLim.x; } else { lo.x = 0.5 + 0.5 * cBoxLim.x; }
        } else {
            if (t.y < 0.5) { hi.y = 0.5 - 0.5 * cBoxLim.y; } else { lo.y = 0.5 + 0.5 * cBoxLim.y; }
        }
    }
    float3 s = 0;
    float wsum = 0;
    [unroll] for (int i = -14; i <= 14; i++) {
        float fi = abs((float)i);
        float w = fi <= l ? 1.0 : (fi <= l + 1.0 ? a : 0.0);
        s += tex2D(s0, clamp(t + st * (float)i, lo, hi)).rgb * w;
        wsum += w;
    }
    return float4(s / max(wsum, 0.0001), 1.0);
}

// Pass 3: temporal smoothing (TemporalSoften in the script), blended with the previous frame
float4 main_temporal(float2 t : TEXCOORD0) : COLOR
{
    return float4(lerp(tex2D(s0, t).rgb, tex2D(s1, t).rgb, cMisc.z), 1.0);
}

// ---- Pass 4: the border -------------------------------------------------------------------

// Uniform 0..1 from (x, y, seed). Stays random at large window coordinates, where the old
// 2D hash lost precision and repeated in visible tiles.
float hash13(float3 p3)
{
    p3 = frac(p3 * 0.1031);
    p3 += dot(p3, p3.zyx + 31.32);
    return frac((p3.x + p3.y) * p3.z);
}

// AddGrainC's grain: one Gaussian sample per pixel (Box-Muller), a fresh field per frame unless
// static (the seed is a third coordinate, so moving grain doesn't slide)
float gaussNoise(float2 p)
{
    float2 q = floor(p);
    float u1 = max(hash13(float3(q, cMisc.w)), 1e-6);
    float u2 = hash13(float3(q.yx, cMisc.w + 101.0));
    return sqrt(-2.0 * log(u1)) * cos(6.2831853 * u2);
}

float Phi(float x)       // normal distribution, for the gradient's edge and the feather
{
    // Clamped: it is 0 or 1 beyond +-4 anyway, and far out the cube and tanh's exp() overflow
    // to infinity, which made the feather's alpha NaN across the picture
    x = clamp(x, -4.0, 4.0);
    return saturate(0.5 * (1.0 + tanh(0.7978845608 * (x + 0.044715 * x * x * x))));
}

// Distance (window px) from the picture, across the border; negative inside the picture
float outside(float2 p)
{
    return cMisc.x > 0.5 ? max(cPic.x - p.x, p.x - cPic.x - cPic.z) : max(cPic.y - p.y, p.y - cPic.y - cPic.w);
}

float3 sampleS(float u, float v, bool pillar, bool sideA)
{
    if (cBoxLim.z > 0.5) {                  // Clone: don't let the filter mix the two clips
        float h = 0.5 * (pillar ? cBoxLim.x : cBoxLim.y);
        u = sideA ? min(u, 0.5 - h) : max(u, 0.5 + h);
    }
    return tex2D(s0, pillar ? float2(u, v) : float2(v, u)).rgb;
}

// Feather in window px, capped like the script (a sixth of the picture)
float featherPx()
{
    return cFeather.x > 0.0 ? min(cFeather.x, (cMisc.x > 0.5 ? cPic.z : cPic.w) / 6.0) : 0.0;
}

// The border's Y'CbCr at window position p
float3 borderYcc(float2 p)
{
    bool pillar = cMisc.x > 0.5;
    float div = cStyle.y;                   // BDivider takes its width from the border
    float lo = (pillar ? cPic.x : cPic.y) - div;
    float size = (pillar ? cPic.z : cPic.w) + 2.0 * div;
    float scr = pillar ? cScreen.x : cScreen.y;
    float pos = pillar ? p.x : p.y;
    float other = saturate(((pillar ? p.y : p.x) - (pillar ? cPic.y : cPic.x)) / (pillar ? cPic.w : cPic.z));
    float bA = lo;
    float bB = scr - lo - size;
    bool sideA = pos < lo + 0.5 * size;
    float border = sideA ? bA : bB;
    // f: across the border, as the script's clip lies: A (left/top) from the screen edge, B from the picture
    float f = sideA ? saturate(pos / max(bA, 1.0)) : saturate((pos - lo - size) / max(bB, 1.0));
    float style = cStyle.x;
    // Frosty with Feather: the script stretches the strip over the border plus 3 x Feather of the picture
    float fx = 3.0 * featherPx();
    float fF = sideA ? saturate(pos / max(bA + fx, 1.0)) : saturate((pos - lo - size + fx) / max(bB + fx, 1.0));

    if (style > 3.5 && style < 4.5) {       // Plain
        return toYcc(cColor.rgb);
    }
    if (style > 2.5 && style < 3.5) {       // FrostyGradient: 24 px of colour by the picture, 72 px of black, FastBlur(30)
        float x = (sideA ? 1.0 - f : f) * 96.0;
        float c = 1.0 - Phi((x - 24.0) / 30.0);
        return lerp(float3(Y16, C128, C128), toYcc(cColor.rgb), c);
    }
    if (style > 0.5 && style < 2.5) {       // Clone: the edge clip, zoomed (Clone=3) and fitted to the border
        // Inside the picture (feather) the border carries on past its inner edge, up to 3 x Feather
        float ext = 3.0 * featherPx() / max(border, 1.0);
        f = sideA ? clamp(pos / max(bA, 1.0), 0.0, 1.0 + ext) : clamp((pos - lo - size) / max(bB, 1.0), -ext, 1.0);
        float w = sideA ? cClone.y : cClone.z;
        float R = (w >= border) ? cStyle.z : border / max(w, 1.0);
        float zw = max(border, w * R);
        float c = (f * border + (zw - border) * 0.5) / max(zw, 1.0);
        float g = max(sideA ? cClone.x : cClone.w, 1.0);   // the clip held (wider than w with Feather)
        c = sideA ? c * w / g : 1.0 - (1.0 - c) * w / g;
        float3 v = sampleS(sideA ? c * 0.5 : 0.5 + c * 0.5, 0.5 + (other - 0.5) / R, pillar, sideA);
        v.x = sqrt(max(v.x, 0.0));
        return v;
    }
    // Frosty: the outer 1/20 of the blurred clips, stretched across the border, with Blend of the other side flipped
    const float k = 0.05;
    float uOwn = sideA ? fF * k : 1.0 - k + fF * k;
    float uOpp = sideA ? 1.0 - fF * k : k - fF * k;
    float3 own = sampleS(uOwn, other, pillar, sideA);
    float3 opp = sampleS(uOpp, other, pillar, !sideA);
    own.x = sqrt(max(own.x, 0.0));
    opp.x = sqrt(max(opp.x, 0.0));
    return lerp(own, opp, cFeather.y);
}

// Clone with Feather: the picture by its own edge, blurred like the border. The script blurs the
// clone strip and the picture's first 3 x Feather together, so the picture fades into a blurred
// copy of itself rather than into the border's content.
float3 clonePicture(float2 p)
{
    bool pillar = cMisc.x > 0.5;
    float lo = pillar ? cPic.x : cPic.y;
    float size = pillar ? cPic.z : cPic.w;
    float pos = pillar ? p.x : p.y;
    float other = saturate(((pillar ? p.y : p.x) - (pillar ? cPic.y : cPic.x)) / (pillar ? cPic.w : cPic.z));
    bool sideA = pos < lo + 0.5 * size;
    float g = max(sideA ? cClone.x : cClone.w, 1.0);
    float c = sideA ? (pos - lo) / g : 1.0 - (lo + size - pos) / g;
    float3 v = sampleS(sideA ? c * 0.5 : 0.5 + c * 0.5, other, pillar, sideA);
    v.x = sqrt(max(v.x, 0.0));
    return v;
}

// AddGrainC-like grain, then back to RGB
float3 grained(float3 ycc, float2 p)
{
    // std sqrt(var) in 8-bit levels, rounded to whole levels like AddGrainC's 8-bit noise; luma only
    ycc.x += round(gaussNoise(p) * cGrain.x * 255.0) / 255.0;
    return toRgb(ycc);
}

// Levels gamma, Tweak and AddGrainC, in Y'CbCr like the script
float3 toned(float3 ycc, float2 p)
{
    float y = Y16 + (219.0 / 255.0) * pow(saturate((ycc.x - Y16) * (255.0 / 219.0)), 1.0 / max(cTone.w, 0.05));
    y = (y - Y16) * cTone.y + Y16 + cTone.x;
    float2 c = (ycc.yz - C128) * cTone.z + C128;
    return grained(float3(y, c), p);
}

float4 main_border(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    float o = outside(p);
    if (o >= 0.0 && o < cStyle.y) {         // BDivider: a line between picture and border
        return float4(cDivColor.rgb, 1.0);
    }
    return float4(toned(borderYcc(p), p), 1.0);
}

// After the picture: the script's feather (alpha-blended). Its mask is white over the border and
// Feather px into the picture, blurred by Feather / 2.25: half-way at Feather px in, gone by about 2x.
float4 main_feather(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    bool side = cMisc.x > 0.5;
    float d = side ? min(p.x - cPic.x, cPic.x + cPic.z - p.x) : min(p.y - cPic.y, cPic.y + cPic.w - p.y);
    float F = max(featherPx(), 0.5);
    if (d < 0.0 || d > 3.0 * F) {           // outside the picture, or past the fade: leave it alone
        return float4(0.0, 0.0, 0.0, 0.0);
    }
    float a = Phi((F - d) / max(F / 2.25, 0.5));
    return float4(toned(borderYcc(p), p), a);
}
)";

    static const char* const ENTRIES[] = { "main_gather", "main_box", "main_temporal", "main_border", "main_feather" };

    static double Clamp(double v, double lo, double hi)
    {
        return v < lo ? lo : v > hi ? hi : v;
    }

    // ---- Layout (port of the script's crop logic) -----------------------------------------

    Layout ComputeLayout(int vw, int vh, double par, int sw, int sh, const Settings& s, const float* bars)
    {
        Layout o;
        if (vw <= 0 || vh <= 0 || sw <= 0 || sh <= 0) {
            o.w = std::max(sw, 1);
            o.h = std::max(sh, 1);
            return o;
        }
        if (!(par > 0)) {
            par = 1.0;
        }
        double l = std::abs(s.iCropLeft), t = std::abs(s.iCropTop), r = std::abs(s.iCropRight), b = std::abs(s.iCropBottom);
        if (bars) {
            l += bars[0] * vw;
            t += bars[1] * vh;
            r += bars[2] * vw;
            b += bars[3] * vh;
        }
        // Never crop away more than 90% of either dimension
        const double maxW = vw * 0.9, maxH = vh * 0.9;
        if (l + r > maxW) {
            double k = maxW / (l + r);
            l *= k;
            r *= k;
        }
        if (t + b > maxH) {
            double k = maxH / (t + b);
            t *= k;
            b *= k;
        }

        const double screenDar = (double)sw / sh;
        double cropW = vw - l - r, cropH = vh - t - b;
        double croppedDar = cropW * par / cropH;

        const double p = Clamp(s.iSideCrop, 0, 100) / 100.0;
        if (screenDar > croppedDar && p > 0) {
            // Side borders: crop the bottom only, the borders shrink by SIDE_CROP %
            double want = p * screenDar + (1 - p) * croppedDar;
            double extra = cropH - cropW * par / want;
            b += std::max(0.0, std::min(extra, cropH * 0.9));
        }
        const double q = Clamp(s.iTBCrop, 0, 100) / 100.0;
        if (screenDar < croppedDar && q > 0) {
            // Top/bottom borders: crop left and right evenly, the borders shrink by TB_CROP %
            double want = 1.0 / (q / screenDar + (1 - q) / croppedDar);
            double extra = std::max(0.0, std::min(cropW - cropH * want / par, cropW * 0.9));
            l += extra / 2;
            r += extra / 2;
        }
        cropW = vw - l - r;
        cropH = vh - t - b;
        croppedDar = cropW * par / cropH;

        o.u0 = l / vw;
        o.u1 = 1.0 - r / vw;
        o.v0 = t / vh;
        o.v1 = 1.0 - b / vh;
        o.pillar = screenDar >= croppedDar;
        if (o.pillar) {
            o.h = sh;
            o.w = sh * croppedDar;
            o.x = (sw - o.w) / 2;
            o.y = 0;
        } else {
            o.w = sw;
            o.h = sw / croppedDar;
            o.x = 0;
            o.y = (sh - o.h) / 2;
        }
        return o;
    }

    // ---- Black bars detection ---------------------------------------------------------------

    void CBarDetector::Reset(int thr, int jump, int coverage)
    {
        m_samples.clear();
        m_thr = thr;
        m_jump = jump;
        m_coverage = std::max(1, std::min(100, coverage));
    }

    bool CBarDetector::AddFrame(const std::vector<int>& luma, int w, int h)
    {
        Sample smp;
        if (!Scan(luma, w, h, m_thr, m_jump, smp.side)) {
            return false;
        }
        smp.w = w;
        smp.h = h;
        m_samples.push_back(smp);
        return true;
    }

    void CBarDetector::Result(float out[4]) const
    {
        for (int i = 0; i < 4; i++) {
            out[i] = 0;
        }
        if (m_samples.size() < 2) {
            return;
        }
        for (int side = 0; side < 4; side++) {
            std::vector<float> v;
            for (const Sample& smp : m_samples) {
                if (smp.side[side] < 0) {
                    continue;
                }
                float size = (side == 0 || side == 2) ? (float)smp.w : (float)smp.h;
                v.push_back(smp.side[side] / size);
            }
            if (v.size() < 2) {
                continue;
            }
            std::sort(v.begin(), v.end(), [](float a, float b) { return a > b; });   // biggest first
            int need = std::max(1, ((int)v.size() * m_coverage + 99) / 100);        // ceil
            out[side] = v[need - 1];
        }
    }

    // ---- CBarFollower ---------------------------------------------------------------------------

    void CBarFollower::Reset()
    {
        for (int i = 0; i < 4; i++) {
            m_cur[i] = 0;
            m_count[i] = 0;
        }
    }

    bool CBarFollower::Add(const int side[4], int w, int h)
    {
        const float tol = 0.006f;       // 0.6% of the frame: measuring noise
        const int growN = 4, shrinkN = 2;
        bool changed = false;
        for (int i = 0; i < 4; i++) {
            if (side[i] < 0) {
                continue;               // unclear in this frame
            }
            const float v = side[i] / (float)((i == 0 || i == 2) ? w : h);
            for (int k = KEEP - 1; k > 0; k--) {
                m_hist[i][k] = m_hist[i][k - 1];
            }
            m_hist[i][0] = v;           // newest first
            m_count[i] = std::min(KEEP, m_count[i] + 1);

            // Picture showing where the crop is: crop less, soon (to the bigger of the two when
            // they agree, so no thin black line is left; else to the smaller)
            if (m_count[i] >= shrinkN) {
                bool all = true;
                float lo = 1, hi = 0;
                for (int k = 0; k < shrinkN; k++) {
                    all = all && m_hist[i][k] < m_cur[i] - tol;
                    lo = std::min(lo, m_hist[i][k]);
                    hi = std::max(hi, m_hist[i][k]);
                }
                if (all) {
                    m_cur[i] = hi - lo <= 2 * tol ? hi : lo;
                    changed = true;
                    continue;
                }
            }
            // Bars that stay: crop to the biggest of the matching samples. Bigger by more than the
            // noise is a new scene; bigger by less just trims the last line of bar.
            if (m_count[i] >= growN) {
                float lo = 1, hi = 0;
                for (int k = 0; k < growN; k++) {
                    lo = std::min(lo, m_hist[i][k]);
                    hi = std::max(hi, m_hist[i][k]);
                }
                if (hi - lo <= 2 * tol && lo >= m_cur[i] - tol && hi > m_cur[i] + 1e-4f) {
                    m_cur[i] = hi;
                    changed = true;
                }
            }
        }
        return changed;
    }

    // One frame: {left, top, right, bottom} in pixels, -1 for an unclear side. False if black all over.
    bool CBarDetector::Scan(const std::vector<int>& y, int w, int h, int thr, int jump, int out[4])
    {
        if (w < 4 || h < 4 || (int)y.size() < w * h) {
            return false;
        }
        std::vector<double> m(std::max(w, h));
        for (int row = 0; row < h; row++) {
            long long s = 0;
            const int base = row * w;
            for (int x = 0; x < w; x++) {
                s += y[base + x];
            }
            m[row] = (double)s / w;
        }
        int t = 0;
        while (t < h / 2 && m[t] <= thr) {
            t++;
        }
        if (t >= h / 2) {
            return false;
        }
        int b = 0;
        while (b < h / 2 && m[h - 1 - b] <= thr) {
            b++;
        }
        // A side counts when the picture past the bar is clearly brighter than the bar itself (real
        // bars are flat black; a fade or dark scene has no such step). Measured against the bar, not
        // the threshold, so dark-graded scenes next to black bars still count.
        auto barMean = [&m](int from, int n, int step) {
            double s = 0;
            for (int i = 0; i < n; i++) {
                s += m[from + i * step];
            }
            return n > 0 ? s / n : 0.0;
        };
        const int tv = t == 0 ? 0 : (t + 1 < h && (m[t] + m[t + 1]) / 2 >= barMean(0, t, 1) + jump) ? t : -1;
        const int bv = b == 0 ? 0 : (b + 1 < h && (m[h - 1 - b] + m[h - 2 - b]) / 2 >= barMean(h - 1, b, -1) + jump) ? b : -1;

        const int y0 = t, y1 = h - b;
        for (int x = 0; x < w; x++) {
            long long s = 0;
            for (int row = y0; row < y1; row++) {
                s += y[row * w + x];
            }
            m[x] = y1 > y0 ? (double)s / (y1 - y0) : 0;
        }
        int l = 0;
        while (l < w / 2 && m[l] <= thr) {
            l++;
        }
        if (l >= w / 2) {
            return false;
        }
        int r = 0;
        while (r < w / 2 && m[w - 1 - r] <= thr) {
            r++;
        }
        const int lv = l == 0 ? 0 : (l + 1 < w && (m[l] + m[l + 1]) / 2 >= barMean(0, l, 1) + jump) ? l : -1;
        const int rv = r == 0 ? 0 : (r + 1 < w && (m[w - 1 - r] + m[w - 2 - r]) / 2 >= barMean(w - 1, r, -1) + jump) ? r : -1;
        out[0] = lv;
        out[1] = tv;
        out[2] = rv;
        out[3] = bv;
        return true;
    }

    // ---- Direct3D helpers ----------------------------------------------------------------------

    // Full-target quad; texture coordinates u0,v0 .. u1,v1. Sampler 0 and 1 bilinear, clamped.
    static void DrawQuad(IDirect3DDevice9* pDev, float w, float h, float u0, float v0, float u1, float v1, bool bBlend)
    {
        struct Vertex {
            float x, y, z, rhw, u, v;
        };
        Vertex v[4] = {
            { -0.5f,     -0.5f,     0.5f, 2.0f, u0, v0 },
            { w - 0.5f,  -0.5f,     0.5f, 2.0f, u1, v0 },
            { w - 0.5f,  h - 0.5f,  0.5f, 2.0f, u1, v1 },
            { -0.5f,     h - 0.5f,  0.5f, 2.0f, u0, v1 },
        };

        pDev->SetRenderState(D3DRS_CULLMODE, D3DCULL_NONE);
        pDev->SetRenderState(D3DRS_LIGHTING, FALSE);
        pDev->SetRenderState(D3DRS_ZENABLE, FALSE);
        pDev->SetRenderState(D3DRS_STENCILENABLE, FALSE);
        pDev->SetRenderState(D3DRS_ALPHATESTENABLE, FALSE);
        pDev->SetRenderState(D3DRS_SCISSORTESTENABLE, FALSE);
        pDev->SetRenderState(D3DRS_COLORWRITEENABLE, D3DCOLORWRITEENABLE_ALPHA | D3DCOLORWRITEENABLE_BLUE | D3DCOLORWRITEENABLE_GREEN | D3DCOLORWRITEENABLE_RED);
        pDev->SetRenderState(D3DRS_ALPHABLENDENABLE, bBlend ? TRUE : FALSE);
        if (bBlend) {
            pDev->SetRenderState(D3DRS_SRCBLEND, D3DBLEND_SRCALPHA);
            pDev->SetRenderState(D3DRS_DESTBLEND, D3DBLEND_INVSRCALPHA);
            pDev->SetRenderState(D3DRS_BLENDOP, D3DBLENDOP_ADD);
        }
        for (DWORD i = 0; i < 2; i++) {
            pDev->SetSamplerState(i, D3DSAMP_MAGFILTER, D3DTEXF_LINEAR);
            pDev->SetSamplerState(i, D3DSAMP_MINFILTER, D3DTEXF_LINEAR);
            pDev->SetSamplerState(i, D3DSAMP_MIPFILTER, D3DTEXF_NONE);
            pDev->SetSamplerState(i, D3DSAMP_ADDRESSU, D3DTADDRESS_CLAMP);
            pDev->SetSamplerState(i, D3DSAMP_ADDRESSV, D3DTADDRESS_CLAMP);
        }
        pDev->SetFVF(D3DFVF_XYZRHW | D3DFVF_TEX1);
        pDev->DrawPrimitiveUP(D3DPT_TRIANGLEFAN, 2, v, sizeof(v[0]));

        if (bBlend) {
            pDev->SetRenderState(D3DRS_ALPHABLENDENABLE, FALSE);
        }
        pDev->SetTexture(0, nullptr);
        pDev->SetTexture(1, nullptr);
    }

    static bool SetTarget(IDirect3DDevice9* pDev, IDirect3DTexture9* pTex)
    {
        CComPtr<IDirect3DSurface9> pSurface;
        return pTex && SUCCEEDED(pTex->GetSurfaceLevel(0, &pSurface)) && SUCCEEDED(pDev->SetRenderTarget(0, pSurface));
    }

    // ---- CDownscaler ----------------------------------------------------------------------------

    void CDownscaler::Release()
    {
        for (int i = 0; i < 3; i++) {
            m_pTex[i].Release();
            m_size[i] = CSize();
        }
        m_bFailed = false;
    }

    IDirect3DTexture9* CDownscaler::Run(IDirect3DDevice9* pDev, IDirect3DTexture9* pVideo, CRect& src, int lines, D3DFORMAT fmt)
    {
        if (!pDev || !pVideo || lines <= 0 || src.IsRectEmpty() || m_bFailed) {
            return nullptr;
        }
        const int shortSide = std::min(src.Width(), src.Height());
        if (shortSide <= lines) {
            return nullptr;
        }
        D3DSURFACE_DESC desc;
        if (FAILED(pVideo->GetLevelDesc(0, &desc)) || desc.Width == 0 || desc.Height == 0) {
            return nullptr;
        }
        const CSize goal = FrostyDownscaleSize(src.Size(), lines);

        CComPtr<IDirect3DSurface9> pOldRT;
        pDev->GetRenderTarget(0, &pOldRT);
        IDirect3DTexture9* pSrc = pVideo;
        float u0 = (float)src.left / desc.Width, v0 = (float)src.top / desc.Height;
        float u1 = (float)src.right / desc.Width, v1 = (float)src.bottom / desc.Height;
        CSize cur = src.Size();
        IDirect3DTexture9* pOut = nullptr;
        for (int i = 0; i < 3; i++) {
            CSize next = goal;
            if (i < 2 && std::min(cur.cx, cur.cy) >= 2 * lines) {
                next = CSize((cur.cx + 1) / 2, (cur.cy + 1) / 2);      // halve: each pixel is a 2x2 average
            }
            if (!m_pTex[i] || m_size[i] != next) {
                m_pTex[i].Release();
                m_size[i] = CSize();
                if (FAILED(pDev->CreateTexture(next.cx, next.cy, 1, D3DUSAGE_RENDERTARGET, fmt, D3DPOOL_DEFAULT, &m_pTex[i], nullptr))) {
                    m_bFailed = true;   // not on this device; play at full size
                    pOut = nullptr;
                    break;
                }
                m_size[i] = next;
            }
            if (!SetTarget(pDev, m_pTex[i])) {
                pOut = nullptr;
                break;
            }
            pDev->SetPixelShader(nullptr);
            pDev->SetTexture(0, pSrc);
            DrawQuad(pDev, (float)next.cx, (float)next.cy, u0, v0, u1, v1, false);
            pSrc = pOut = m_pTex[i];
            u0 = v0 = 0.0f;
            u1 = v1 = 1.0f;
            cur = next;
            if (next == goal) {
                break;
            }
        }
        if (pOldRT) {
            pDev->SetRenderTarget(0, pOldRT);
        }
        if (!pOut) {
            return nullptr;
        }
        src = CRect(CPoint(0, 0), goal);
        return pOut;
    }

    // ---- CRenderer -------------------------------------------------------------------------------

    void CRenderer::Release()
    {
        for (auto& ps : m_pPS) {
            ps.Release();
        }
        for (auto& tex : m_pTex) {
            tex.Release();
        }
        m_bw = m_bh = 0;
        m_bShadersFailed = false;
        m_bTargetsFailed = false;
        m_bReady = false;
        m_lastKey.Empty();
        m_pSampleRT.Release();
        m_pSampleSys.Release();
        m_sampleSize = CSize();
    }

    void CRenderer::ResetDetection()
    {
        m_bDetectorInit = false;
        m_bLocked = false;
        m_bHaveBars = false;
        m_detectKey.Empty();
    }

    bool CRenderer::InitShaders(IDirect3DDevice9* /*pDev*/, CPixelShaderCompiler* pPSC, DWORD psVersion)
    {
        if (m_pPS[0]) {
            return true;
        }
        if (m_bShadersFailed || !pPSC || psVersion < D3DPS_VERSION(3, 0)) {     // needs Shader Model 3 (2004+ GPUs)
            m_bShadersFailed = true;
            return false;
        }
        for (int i = 0; i < PS_COUNT; i++) {
            if (FAILED(pPSC->CompileShader(SHADER_SRC, ENTRIES[i], "ps_3_0", 0, &m_pPS[i]))) {
                TRACE(_T("FrostyBorders: shader %hs failed to compile\n"), ENTRIES[i]);
                for (auto& ps : m_pPS) {
                    ps.Release();
                }
                m_bShadersFailed = true;
                return false;
            }
        }
        return true;
    }

    bool CRenderer::InitTargets(IDirect3DDevice9* pDev, int bw, int bh)
    {
        if (m_pTex[0] && m_bw == bw && m_bh == bh) {
            return true;
        }
        if (m_bTargetsFailed && m_bw == bw && m_bh == bh) {
            return false;
        }
        for (auto& tex : m_pTex) {
            tex.Release();
        }
        m_bw = bw;
        m_bh = bh;
        m_lastKey.Empty();
        // 16-bit float keeps the heavy blur free of banding; 8-bit is the fallback
        const D3DFORMAT formats[] = { D3DFMT_A16B16G16R16F, D3DFMT_A8R8G8B8 };
        for (D3DFORMAT fmt : formats) {
            bool ok = true;
            for (auto& tex : m_pTex) {
                if (FAILED(pDev->CreateTexture(bw, bh, 1, D3DUSAGE_RENDERTARGET, fmt, D3DPOOL_DEFAULT, &tex, nullptr))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                m_bTargetsFailed = false;
                return true;
            }
            for (auto& tex : m_pTex) {
                tex.Release();
            }
        }
        m_bTargetsFailed = true;
        return false;
    }

    bool CRenderer::SampleBars(IDirect3DDevice9* pDev, IDirect3DTexture9* pVideo, const CSize& visible,
                               const Settings& s, bool bLimitedRange)
    {
        if (!s.bBarsDetect || !pVideo || visible.cx <= 0 || visible.cy <= 0) {
            return false;
        }

        // A change in what is measured, or how, starts the measurement again
        CString key;
        key.Format(_T("%d/%d/%d/%ldx%ld/%d/%d"), s.iBarsDarkness, s.iBarsCoverage, s.iBarsSamples,
                   visible.cx, visible.cy, bLimitedRange ? 1 : 0, s.bBarsScene ? 1 : 0);
        bool changed = false;
        if (!m_bDetectorInit || key != m_detectKey) {
            int thr, jump;
            if (bLimitedRange) {        // the frame keeps video levels: black = 16
                thr = s.iBarsDarkness;
                jump = 16;
            } else {                    // full range: video level 16 -> 0, 235 -> 255
                thr = std::max(0, (int)std::lround((s.iBarsDarkness - 16) * 255.0 / 219.0));
                jump = (int)std::lround(16 * 255.0 / 219.0);
            }
            m_detector.Reset(thr, jump, s.iBarsCoverage);
            m_follower.Reset();
            m_thr = thr;
            m_jump = jump;
            changed = m_bHaveBars;
            m_detectKey = key;
            m_bDetectorInit = true;
            m_bLocked = false;
            m_bHaveBars = false;
            m_nextSampleTicks = 0;
            m_lastSignature = -1;
        }
        if (m_bLocked) {
            return changed;
        }
        const LONGLONG now = (LONGLONG)GetTickCount64();
        if (now < m_nextSampleTicks) {
            return changed;
        }
        // Scene by scene: 5 samples a second for as long as it plays. Whole video: quick samples
        // until there is a first result, then one every 1.5 s until enough frames are in.
        m_nextSampleTicks = now + (s.bBarsScene ? 200 : m_detector.ClearFrames() < 3 ? 400 : 1500);

        const int sw = 640;
        const int sh = std::max(120, std::min(640, (int)std::lround(640.0 * visible.cy / visible.cx)));
        if (!m_pSampleRT || m_sampleSize != CSize(sw, sh)) {
            m_pSampleRT.Release();
            m_pSampleSys.Release();
            if (FAILED(pDev->CreateRenderTarget(sw, sh, D3DFMT_X8R8G8B8, D3DMULTISAMPLE_NONE, 0, FALSE, &m_pSampleRT, nullptr))
                    || FAILED(pDev->CreateOffscreenPlainSurface(sw, sh, D3DFMT_X8R8G8B8, D3DPOOL_SYSTEMMEM, &m_pSampleSys, nullptr))) {
                m_pSampleRT.Release();
                m_pSampleSys.Release();
                m_bLocked = true;       // can't measure on this device
                return changed;
            }
            m_sampleSize = CSize(sw, sh);
        }

        D3DSURFACE_DESC desc;
        if (FAILED(pVideo->GetLevelDesc(0, &desc)) || desc.Width == 0 || desc.Height == 0) {
            return changed;
        }

        // Scale the visible frame down into the sample surface and read it back
        CComPtr<IDirect3DSurface9> pOldRT;
        pDev->GetRenderTarget(0, &pOldRT);
        pDev->SetRenderTarget(0, m_pSampleRT);
        pDev->SetPixelShader(nullptr);
        pDev->SetTexture(0, pVideo);
        DrawQuad(pDev, (float)sw, (float)sh, 0, 0, (float)visible.cx / desc.Width, (float)visible.cy / desc.Height, false);
        if (pOldRT) {
            pDev->SetRenderTarget(0, pOldRT);
        }
        if (FAILED(pDev->GetRenderTargetData(m_pSampleRT, m_pSampleSys))) {
            return changed;
        }
        D3DLOCKED_RECT lr;
        if (FAILED(m_pSampleSys->LockRect(&lr, nullptr, D3DLOCK_READONLY))) {
            return changed;
        }
        std::vector<int> luma((size_t)sw * sh);
        long long sum = 0;
        for (int yy = 0; yy < sh; yy++) {
            const BYTE* row = (const BYTE*)lr.pBits + (size_t)yy * lr.Pitch;
            for (int xx = 0; xx < sw; xx++) {
                const BYTE* px = row + xx * 4;                         // B, G, R, X
                int y = (px[2] * 77 + px[1] * 150 + px[0] * 29) >> 8;  // ~0.299R + 0.587G + 0.114B
                luma[(size_t)yy * sw + xx] = y;
                sum += y;
            }
        }
        m_pSampleSys->UnlockRect();

        // Scene by scene: every sample counts (the same frame again just agrees with itself)
        if (s.bBarsScene) {
            int side[4];
            if (!CBarDetector::Scan(luma, sw, sh, m_thr, m_jump, side)) {
                return changed;             // black all over: keep the crop
            }
            if (m_follower.Add(side, sw, sh) || !m_bHaveBars) {
                memcpy(m_bars, m_follower.Bars(), sizeof(m_bars));
                m_bHaveBars = true;
                changed = true;
            }
            return changed;
        }

        // The same frame again (paused, or a still) would count twice
        const double signature = (double)sum / ((double)sw * sh);
        if (m_lastSignature >= 0 && std::abs(signature - m_lastSignature) < 0.02) {
            return changed;
        }
        m_lastSignature = signature;

        if (!m_detector.AddFrame(luma, sw, sh)) {
            return changed;                 // black all over: skipped
        }
        if (m_detector.ClearFrames() >= 2) {
            float r[4];
            m_detector.Result(r);
            if (!m_bHaveBars || memcmp(r, m_bars, sizeof(r)) != 0) {
                memcpy(m_bars, r, sizeof(r));
                m_bHaveBars = true;
                changed = true;
            }
        }
        if (m_detector.ClearFrames() >= std::max(2, s.iBarsSamples)) {
            m_bLocked = true;               // enough frames: keep this result for the rest of the video
        }
        return changed;
    }

    // FastBlur's conversion of a Gaussian sigma into a box radius for n box passes
    static double SigmaToBoxRadius(double s, int iterations)
    {
        const double q = s * s / iterations;
        const int l = (int)std::floor((std::sqrt(12 * q + 1) - 1) * 0.5);
        const double a = (2 * l + 1) * (l * (l + 1) - 3 * q) / (6 * (q - (l + 1) * (l + 1)));
        return l + a;
    }

    Tone EffectiveTone(const Settings& s, bool pillar)
    {
        const int st = s.iStyle;
        const bool frosty = st == CRenderersSettings::FB_STYLE_FROSTY || st == CRenderersSettings::FB_STYLE_FROSTY2;
        const bool clone = st == CRenderersSettings::FB_STYLE_CLONE || st == CRenderersSettings::FB_STYLE_CLONE_ZOOM;
        const bool gradient = st == CRenderersSettings::FB_STYLE_GRADIENT;
        const bool plain = st == CRenderersSettings::FB_STYLE_PLAIN;
        Tone t;
        t.blend = frosty ? (pillar ? 0.2f : 0.1f) : 0.0f;
        if (s.bAutoTone) {
            // The script's defaults: Bright, Cont, Sat, Gamma, Texture, TSoft
            const bool neutral = pillar || frosty || gradient || plain;
            t.bright = neutral ? 0.0f : -20.0f;
            t.cont = neutral ? 1.0f : 0.66f;
            t.sat = (gradient || plain) ? 1.0f : pillar ? 0.85f : 0.66f;
            t.gamma = (frosty && !pillar) ? 0.5f : 1.0f;
            t.grainVar = clone ? 2.5f : plain ? 0.0f : 5.0f;
            const int tsoft = frosty ? 5 : st == CRenderersSettings::FB_STYLE_CLONE_ZOOM ? 1 : 0;
            t.keep = tsoft / (tsoft + 1.0f);        // an average over 2r+1 frames, as a running blend
        } else {
            t.bright = (float)s.iBrightness;
            t.cont = s.iContrast / 100.0f;
            t.sat = s.iSaturation / 100.0f;
            t.gamma = std::max(0.05f, s.iGamma / 100.0f);
            t.grainVar = (float)std::max(0, s.iGrain);
            t.keep = (float)Clamp(s.iSmoothing / 100.0, 0.0, 0.9);
        }
        return t;
    }

    bool CRenderer::Prepare(IDirect3DDevice9* pDev, CPixelShaderCompiler* pPSC, DWORD psVersion,
                            IDirect3DTexture9* pVideo, const CRect& srcRect, const CRect& dstRect,
                            const CSize& window, bool bPillar, const Settings& s, int sourceLines)
    {
        m_bReady = false;
        if (!pDev || !pVideo || window.cx <= 0 || window.cy <= 0 || dstRect.IsRectEmpty()) {
            return false;
        }
        if (!InitShaders(pDev, pPSC, psVersion)) {
            return false;
        }
        D3DSURFACE_DESC desc;
        if (FAILED(pVideo->GetLevelDesc(0, &desc)) || desc.Width == 0 || desc.Height == 0) {
            return false;
        }

        m_window = window;
        m_dst = dstRect;
        m_bPillar = bPillar;
        m_scale = std::min(window.cx, window.cy) / 1080.0;
        m_bHD = (sourceLines > 0 ? sourceLines : srcRect.Height()) >= 600;   // the video's own size, even when downscaled
        m_tone = EffectiveTone(s, bPillar);
        m_frameCount++;

        const int st = s.iStyle;
        const bool frosty = st == CRenderersSettings::FB_STYLE_FROSTY || st == CRenderersSettings::FB_STYLE_FROSTY2;
        const bool clone = st == CRenderersSettings::FB_STYLE_CLONE || st == CRenderersSettings::FB_STYLE_CLONE_ZOOM;
        if (!frosty && !clone) {        // Gradient and Plain are drawn straight from their colour
            m_lastKey.Empty();
            m_bClone = false;
            m_bReady = true;
            return true;
        }

        // ---- The two clips the script blurs, and how much (window pixels) ----
        // "across" is the border axis (x for side borders), "along" the other one.
        const double picAcross = bPillar ? dstRect.Width() : dstRect.Height();
        const double picAlong = bPillar ? dstRect.Height() : dstRect.Width();
        const double scrAcross = bPillar ? window.cx : window.cy;
        const double div = std::max(0, s.iDivider) * m_scale;
        const double borderA = std::max(0.0, (bPillar ? dstRect.left : dstRect.top) - div);
        const double borderB = std::max(0.0, scrAcross - (bPillar ? dstRect.right : dstRect.bottom) - div);
        const double userBlur = s.iBlur * (bPillar ? dstRect.Height() / 1080.0 : dstRect.Width() / 1920.0);

        double a0, a1, b0, b1;          // the clips, as fractions of the picture across
        double sigAcross, sigAlong;     // FastBlur's blur and y_blur, turned to the screen's axes
        double extentAcross;            // window px of picture behind one clip (the wider one)
        if (frosty) {
            // StackHorizontal(left quarter, right quarter).FastBlur(FrostyCrop / 16, y_blur = height / 10)
            const double q = Clamp(s.iStrip / 100.0, 0.05, 0.5);
            a0 = 0; a1 = q; b0 = 1 - q; b1 = 1;
            const double crop = picAcross * (1 - q);
            sigAcross = s.iBlur > 0 ? userBlur : crop / (st == CRenderersSettings::FB_STYLE_FROSTY2 ? 4.0 : 16.0);
            sigAlong = picAlong / 10.0;
            extentAcross = q * picAcross;
        } else {
            // The picture's edge, as wide as the border (at most half the picture), FastBlur(size / 75 or / 25)
            const double wA = std::min(borderA, picAcross / 2), wB = std::min(borderB, picAcross / 2);
            // With Feather the clip runs on 3 x Feather past the border's inner edge, so the feather can
            // carry the border's own picture on into the video (no seam) while it fades out
            const double feather = s.iFeather > 0 ? std::min(s.iFeather * m_scale, picAcross / 6.0) : 0.0;
            const double gA = std::min(picAcross / 2, wA + 3.0 * feather);
            const double gB = std::min(picAcross / 2, wB + 3.0 * feather);
            a0 = 0; a1 = gA / picAcross; b0 = 1 - gB / picAcross; b1 = 1;
            const double vidSize = picAlong;
            double sigma = s.iBlur > 0 ? userBlur : vidSize / (st == CRenderersSettings::FB_STYLE_CLONE_ZOOM ? 25.0 : 75.0);
            if (st == CRenderersSettings::FB_STYLE_CLONE_ZOOM) {
                // Clone=3 blurs after enlarging the clip: the same blur before it is smaller
                const double wMax = std::max(wA, wB), bMax = std::max(borderA, borderB);
                const double R = (wMax >= bMax) ? 1.618 : bMax / std::max(wMax, 1.0);
                sigma /= R;
            }
            sigAcross = sigAlong = sigma;
            extentAcross = std::max(std::max(gA, gB), 1.0);
            m_cloneW[0] = (float)wA;
            m_cloneW[1] = (float)wB;
            m_cloneG[0] = (float)gA;
            m_cloneG[1] = (float)gB;
        }

        // Buffer size: about 12 texels per sigma (fine enough that the edges behave like FastBlur's),
        // so each box pass stays within its 29 taps
        const double texAcross = std::max(1.0, sigAcross / 12.0), texAlong = std::max(1.0, sigAlong / 12.0);
        int nAcross = 2 * std::max(4, std::min(1024, (int)std::lround(extentAcross / texAcross)));  // two clips
        int nAlong = std::max(8, std::min(2048, (int)std::lround(picAlong / texAlong)));
        const int bw = bPillar ? nAcross : nAlong;
        const int bh = bPillar ? nAlong : nAcross;
        if (!InitTargets(pDev, bw, bh)) {
            return false;
        }
        const double sigTexAcross = sigAcross / (extentAcross / (nAcross / 2));
        const double sigTexAlong = sigAlong / (picAlong / nAlong);
        const double sigTexX = bPillar ? sigTexAcross : sigTexAlong;
        const double sigTexY = bPillar ? sigTexAlong : sigTexAcross;

        // Temporal smoothing: start fresh after any change, otherwise blend by elapsed time
        CString key;
        key.Format(_T("%ld,%ld,%ld,%ld|%ldx%ld|%ld,%ld,%ld,%ld|%d,%d,%d,%d,%d|%dx%d"),
                   dstRect.left, dstRect.top, dstRect.right, dstRect.bottom, window.cx, window.cy,
                   srcRect.left, srcRect.top, srcRect.right, srcRect.bottom,
                   s.iBlur, s.iStrip, s.iStyle, s.iDivider, s.bAutoTone ? 1 : 0, bw, bh);
        key.AppendFormat(_T("|%d"), s.iFeather);
        const LONGLONG now = (LONGLONG)GetTickCount64();
        float keep = 0;
        if (key == m_lastKey && m_lastTicks > 0 && m_tone.keep > 0) {
            const double dt = std::max(0.0, (now - m_lastTicks) / 1000.0);
            keep = (float)std::pow((double)m_tone.keep, dt * 30.0);      // the script's per frame, at 30 fps
        }
        m_lastKey = key;
        m_lastTicks = now;

        const float W = (float)desc.Width, H = (float)desc.Height;
        const double halfN = nAcross / 2.0;
        SetConstants(pDev, s);
        float c[5][4] = {
            { (float)srcRect.left / W, (float)srcRect.top / H, (float)srcRect.right / W, (float)srcRect.bottom / H },
            { (float)a0, (float)a1, (float)b0, (float)b1 },
            { (float)((a1 - a0) / halfN), (float)((b1 - b0) / halfN), (float)(1.0 / nAlong), 0 },
            { 0, 0, 0, 0 },
            { 1.0f / bw, 1.0f / bh, clone ? 1.0f : 0.0f, 0 },
        };
        pDev->SetPixelShaderConstantF(2, c[0], 1);
        pDev->SetPixelShaderConstantF(10, &c[1][0], 4);
        float misc[4] = { bPillar ? 1.0f : 0.0f, 0, keep, 0 };
        pDev->SetPixelShaderConstantF(3, misc, 1);

        // 1. gather the two clips -> tex 0
        if (!SetTarget(pDev, m_pTex[0])) {
            return false;
        }
        pDev->SetPixelShader(m_pPS[PS_GATHER]);
        pDev->SetTexture(0, pVideo);
        DrawQuad(pDev, (float)bw, (float)bh, 0, 0, 1, 1, false);

        // 2. FastBlur: 3 x (horizontal box, vertical box)
        const double rX = sigTexX > 0.05 ? SigmaToBoxRadius(sigTexX, 3) : 0.0;
        const double rY = sigTexY > 0.05 ? SigmaToBoxRadius(sigTexY, 3) : 0.0;
        int src = 0, dst = 1;
        pDev->SetPixelShader(m_pPS[PS_BOX]);
        for (int i = 0; i < 6; i++) {
            const bool horizontal = (i % 2) == 0;
            const double r = std::min(13.99, std::max(0.0, horizontal ? rX : rY));    // the shader reads 14 texels each side
            if (r <= 0) {
                continue;
            }
            SetTarget(pDev, m_pTex[dst]);
            const float whole = (float)std::floor(r);
            float box[4] = { horizontal ? 1.0f / bw : 0.0f, horizontal ? 0.0f : 1.0f / bh, whole, (float)r - whole };
            pDev->SetPixelShaderConstantF(12, box, 1);
            pDev->SetTexture(0, m_pTex[src]);
            DrawQuad(pDev, (float)bw, (float)bh, 0, 0, 1, 1, false);
            std::swap(src, dst);
        }

        // 3. temporal: tex 3 = mix(blurred, tex 2 (previous), keep); then tex 2 holds this frame
        SetTarget(pDev, m_pTex[3]);
        pDev->SetPixelShader(m_pPS[PS_TEMPORAL]);
        pDev->SetTexture(0, m_pTex[src]);
        pDev->SetTexture(1, m_pTex[2]);
        DrawQuad(pDev, (float)bw, (float)bh, 0, 0, 1, 1, false);
        std::swap(m_pTex[2], m_pTex[3]);

        m_bClone = clone;
        pDev->SetPixelShader(nullptr);
        m_bReady = true;
        return true;
    }

    // Constants for the border passes (c0, c1, c3-c9, c13 texel size, c14)
    void CRenderer::SetConstants(IDirect3DDevice9* pDev, const Settings& s)
    {
        auto rgb = [](int col, float out[4]) {
            out[0] = ((col >> 16) & 0xFF) / 255.0f;
            out[1] = ((col >> 8) & 0xFF) / 255.0f;
            out[2] = (col & 0xFF) / 255.0f;
            out[3] = 1.0f;
        };
        const float seed = s.bGrainStatic ? 7.0f : (float)(m_frameCount % 997);
        float c0[2][4] = {
            { (float)m_window.cx, (float)m_window.cy, 1.0f / m_window.cx, 1.0f / m_window.cy },
            { (float)m_dst.left, (float)m_dst.top, (float)m_dst.Width(), (float)m_dst.Height() },
        };
        pDev->SetPixelShaderConstantF(0, &c0[0][0], 2);
        float c3[7][4] = {
            { m_bPillar ? 1.0f : 0.0f, 0, 0, seed },
            { m_tone.bright / 255.0f, m_tone.cont, m_tone.sat, m_tone.gamma },
            { std::sqrt(std::max(0.0f, m_tone.grainVar)) / 255.0f, m_bHD ? 1.0f : 0.0f, 0, 0 },
            { (float)(std::max(0, s.iFeather) * m_scale), m_tone.blend, 0, 0 },
            { (float)s.iStyle, (float)(std::max(0, s.iDivider) * m_scale),
              s.iStyle == CRenderersSettings::FB_STYLE_CLONE_ZOOM ? 1.618f : 1.0f, 0 },
            { 0, 0, 0, 1 },
            { 0, 0, 0, 1 },
        };
        rgb(s.iBorderColor, c3[5]);
        rgb(s.iDividerColor, c3[6]);
        pDev->SetPixelShaderConstantF(3, &c3[0][0], 7);
        float c13[2][4] = {
            { m_bw > 0 ? 1.0f / m_bw : 0, m_bh > 0 ? 1.0f / m_bh : 0, m_bClone ? 1.0f : 0.0f, 0 },
            { m_cloneG[0], m_cloneW[0], m_cloneW[1], m_cloneG[1] },
        };
        pDev->SetPixelShaderConstantF(13, &c13[0][0], 2);
    }

    void CRenderer::DrawBorder(IDirect3DDevice9* pDev, const Settings& s)
    {
        if (!m_bReady) {
            return;
        }
        SetConstants(pDev, s);
        pDev->SetPixelShader(m_pPS[PS_BORDER]);
        pDev->SetTexture(0, m_pTex[2]);
        DrawQuad(pDev, (float)m_window.cx, (float)m_window.cy, 0, 0, 1, 1, false);
        pDev->SetPixelShader(nullptr);
    }

    void CRenderer::DrawFeather(IDirect3DDevice9* pDev, const Settings& s)
    {
        if (!m_bReady || s.iFeather <= 0) {
            return;
        }
        SetConstants(pDev, s);
        pDev->SetPixelShader(m_pPS[PS_FEATHER]);
        pDev->SetTexture(0, m_pTex[2]);
        DrawQuad(pDev, (float)m_window.cx, (float)m_window.cy, 0, 0, 1, 1, true);
        pDev->SetPixelShader(nullptr);
    }
}
