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
    // c0: window size (w, h, 1/w, 1/h)
    // c1: picture rectangle in the window (x, y, w, h)
    // c2: shown part of the video in texture coordinates (u0, v0, u1, v1)
    // c3: pillar (1 = side borders), edge strip (0..0.5), temporal keep (0..1), grain seed
    // c4: brightness (-1..1), contrast, saturation, gamma
    // c5: grain strength, unused, blur step x, blur step y (texture coordinates)
    // c6: feather width in window pixels
    // c7: style (FB_STYLE_*), divider width in window pixels
    // c8: border colour (rgb), c9: divider colour (rgb)
    static const char* const SHADER_SRC = R"(
sampler s0 : register(s0);
sampler s1 : register(s1);
float4 cScreen  : register(c0);
float4 cPic     : register(c1);
float4 cCrop    : register(c2);
float4 cMisc    : register(c3);
float4 cTone    : register(c4);
float4 cGrain   : register(c5);
float4 cFeather : register(c6);
float4 cStyle   : register(c7);
float4 cColor   : register(c8);
float4 cDivColor: register(c9);

// Pass 1: the picture where the picture is; in the borders, the picture's edge strip
// stretched outwards and mirrored, so it meets the picture smoothly.
float4 main_edges(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    float2 ab = (p - cPic.xy) / cPic.zw;
    float strip = cMisc.y;
    if (cMisc.x > 0.5) {
        float right = cScreen.x - cPic.x - cPic.z;
        if (ab.x < 0.0) {
            ab.x = (1.0 - p.x / max(cPic.x, 1.0)) * strip;
        } else if (ab.x > 1.0) {
            ab.x = 1.0 - ((p.x - cPic.x - cPic.z) / max(right, 1.0)) * strip;
        }
    } else {
        float bottom = cScreen.y - cPic.y - cPic.w;
        if (ab.y < 0.0) {
            ab.y = (1.0 - p.y / max(cPic.y, 1.0)) * strip;
        } else if (ab.y > 1.0) {
            ab.y = 1.0 - ((p.y - cPic.y - cPic.w) / max(bottom, 1.0)) * strip;
        }
    }
    float2 uv = lerp(cCrop.xy, cCrop.zw, saturate(ab));
    return float4(tex2D(s0, uv).rgb, 1.0);
}

// Pass 1, Clone styles: each border shows the picture's own edge region of the same width
// (at most half the picture), not mirrored, like FrostyBorders' Clone=1. With cStyle.z > 1
// (Clone=3) that region is enlarged by cStyle.z around its centre first.
float cloneCoord(float f, float border, float w, float zoom)
{
    // f: 0..1 across the border, w: clone width (picture px), returns 0..w
    float R = (w >= border) ? zoom : border / max(w, 1.0);
    float zw = max(border, w * R);
    return (f * border + (zw - border) * 0.5) * w / zw;
}

float4 main_clone(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    float2 ab = (p - cPic.xy) / cPic.zw;
    float zoom = cStyle.z;
    if (cMisc.x > 0.5) {
        float picW = cPic.z;
        if (ab.x < 0.0 || ab.x > 1.0) {
            bool left = ab.x < 0.0;
            float border = left ? cPic.x : cScreen.x - cPic.x - picW;
            float w = min(border, 0.5 * picW);
            float f = left ? p.x / max(border, 1.0) : (p.x - cPic.x - picW) / max(border, 1.0);
            float col = cloneCoord(f, border, w, zoom);
            ab.x = left ? col / picW : (picW - w + col) / picW;
            float R = (w >= border) ? zoom : border / max(w, 1.0);
            ab.y = 0.5 + (ab.y - 0.5) / R;
        }
    } else {
        float picH = cPic.w;
        if (ab.y < 0.0 || ab.y > 1.0) {
            bool top = ab.y < 0.0;
            float border = top ? cPic.y : cScreen.y - cPic.y - picH;
            float w = min(border, 0.5 * picH);
            float f = top ? p.y / max(border, 1.0) : (p.y - cPic.y - picH) / max(border, 1.0);
            float row = cloneCoord(f, border, w, zoom);
            ab.y = top ? row / picH : (picH - w + row) / picH;
            float R = (w >= border) ? zoom : border / max(w, 1.0);
            ab.x = 0.5 + (ab.x - 0.5) / R;
        }
    }
    float2 uv = lerp(cCrop.xy, cCrop.zw, saturate(ab));
    return float4(tex2D(s0, uv).rgb, 1.0);
}

// Pass 2: one direction of a gamma-aware Gaussian blur (like FastBlur's default):
// colours are blurred as light, which keeps the borders bright and clean.
#ifdef FB_PS2
float3 lin(float2 uv) { float3 c = tex2D(s0, uv).rgb; return c * c; }     // ps_2_0: gamma 2.0
float3 unlin(float3 c) { return sqrt(max(c, 0.0)); }
#else
float3 lin(float2 uv) { return pow(max(tex2D(s0, uv).rgb, 0.000001), 2.2); }
float3 unlin(float3 c) { return pow(max(c, 0.000001), 1.0 / 2.2); }
#endif

float4 main_blur(float2 t : TEXCOORD0) : COLOR
{
    float2 st = cGrain.zw;
    float3 s = lin(t) * 0.2042;
    s += (lin(t + st) + lin(t - st)) * 0.1802;
    s += (lin(t + 2.0 * st) + lin(t - 2.0 * st)) * 0.1238;
    s += (lin(t + 3.0 * st) + lin(t - 3.0 * st)) * 0.0663;
    s += (lin(t + 4.0 * st) + lin(t - 4.0 * st)) * 0.0276;
    return float4(unlin(s), 1.0);
}

// Pass 3: temporal smoothing, blended with the previous frame's border.
float4 main_temporal(float2 t : TEXCOORD0) : COLOR
{
    return float4(lerp(tex2D(s0, t).rgb, tex2D(s1, t).rgb, cMisc.z), 1.0);
}

// Pass 4: the border with FrostyBorders' tone settings and grain.
float hash(float2 p)
{
    p = frac(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return frac(p.x * p.y);
}

// Distance (window px) from the picture, across the border; negative inside the picture
float outside(float2 p)
{
    return cMisc.x > 0.5 ? max(cPic.x - p.x, p.x - cPic.x - cPic.z) : max(cPic.y - p.y, p.y - cPic.y - cPic.w);
}

float3 borderSource(float2 t, float2 p)
{
    if (cStyle.x > 3.5) {                               // Plain
        return cColor.rgb;
    }
    if (cStyle.x > 2.5) {                               // Gradient: colour by the picture, black outside
        float border = cMisc.x > 0.5 ? (p.x < cPic.x ? cPic.x : cScreen.x - cPic.x - cPic.z)
                                     : (p.y < cPic.y ? cPic.y : cScreen.y - cPic.y - cPic.w);
        float f = saturate(outside(p) / max(border, 1.0));
        return cColor.rgb * (1.0 - smoothstep(0.0, 0.8, f));
    }
    return tex2D(s0, t).rgb;                            // Frosty and Clone: the prepared border
}

float3 toned(float2 t, float2 p)
{
    float3 b = borderSource(t, p);
    b = (b - 0.5) * cTone.y + 0.5 + cTone.x;                          // contrast, brightness
    float l = dot(b, float3(0.299, 0.587, 0.114));
    b = lerp(float3(l, l, l), b, cTone.z);                             // saturation
    b = pow(max(saturate(b), 0.000001), 1.0 / max(cTone.w, 0.05));    // gamma
    float n = hash(floor(p) + cMisc.w) + hash(floor(p) + cMisc.w + 17.13) - 1.0;
    return saturate(b + n * cGrain.x * 2.45);                          // 2.45: n has std ~0.41
}

float4 main_border(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    float o = outside(p);
    if (o >= 0.0 && o < cStyle.y) {                     // BDivider: a line between picture and border
        return float4(cDivColor.rgb, 1.0);
    }
    return float4(toned(t, p), 1.0);
}

// After the picture: fade the border over the picture's edges (alpha-blended).
float4 main_feather(float2 t : TEXCOORD0) : COLOR
{
    float2 p = t * cScreen.xy;
    bool side = cMisc.x > 0.5;
    float d = side ? min(p.x - cPic.x, cPic.x + cPic.z - p.x) : min(p.y - cPic.y, cPic.y + cPic.w - p.y);
    float f = max(min(cFeather.x, 0.5 * (side ? cPic.z : cPic.w)), 0.001);   // the middle stays sharp
    float a = d < 0.0 ? 0.0 : 1.0 - smoothstep(0.0, f, d);
    return float4(toned(t, p), a);
}
)";

    static const char* const ENTRIES[] = { "main_edges", "main_blur", "main_temporal", "main_border", "main_feather", "main_clone" };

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
        const int tv = t == 0 ? 0 : (t + 1 < h && (m[t] + m[t + 1]) / 2 >= thr + jump) ? t : -1;
        const int bv = b == 0 ? 0 : (b + 1 < h && (m[h - 1 - b] + m[h - 2 - b]) / 2 >= thr + jump) ? b : -1;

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
        const int lv = l == 0 ? 0 : (l + 1 < w && (m[l] + m[l + 1]) / 2 >= thr + jump) ? l : -1;
        const int rv = r == 0 ? 0 : (r + 1 < w && (m[w - 1 - r] + m[w - 2 - r]) / 2 >= thr + jump) ? r : -1;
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

    bool CRenderer::InitShaders(IDirect3DDevice9* pDev, CPixelShaderCompiler* pPSC, DWORD psVersion)
    {
        if (m_pPS[0]) {
            return true;
        }
        if (m_bShadersFailed || !pPSC || psVersion < D3DPS_VERSION(2, 0)) {
            m_bShadersFailed = true;
            return false;
        }
        const bool ps3 = psVersion >= D3DPS_VERSION(3, 0);
        CStringA src = ps3 ? "" : "#define FB_PS2 1\n";
        src += SHADER_SRC;
        for (int i = 0; i < PS_COUNT; i++) {
            if (FAILED(pPSC->CompileShader(src, ENTRIES[i], ps3 ? "ps_3_0" : "ps_2_0", 0, &m_pPS[i]))) {
                if (i == PS_CLONE) {    // too big for some ps_2_0 GPUs: Clone falls back to Frosty's edges
                    continue;
                }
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
        key.Format(_T("%d/%d/%d/%ldx%ld/%d"), s.iBarsDarkness, s.iBarsCoverage, s.iBarsSamples,
                   visible.cx, visible.cy, bLimitedRange ? 1 : 0);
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
        // Quick samples until there is a first result, then one every 1.5 s
        m_nextSampleTicks = now + (m_detector.ClearFrames() < 3 ? 400 : 1500);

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

    bool CRenderer::Prepare(IDirect3DDevice9* pDev, CPixelShaderCompiler* pPSC, DWORD psVersion,
                            IDirect3DTexture9* pVideo, const CRect& srcRect, const CRect& dstRect,
                            const CSize& window, bool bPillar, const Settings& s)
    {
        m_bReady = false;
        if (!pDev || !pVideo || window.cx <= 0 || window.cy <= 0 || dstRect.IsRectEmpty()) {
            return false;
        }
        if (!InitShaders(pDev, pPSC, psVersion)) {
            return false;
        }
        m_scale = std::min(window.cx, window.cy) / 1080.0;      // settings are "pixels at 1080 lines"

        // The border is prepared in a small buffer. Strong blurs use 1/16 of the window; light
        // ones (Clone) a bigger buffer, so the detail they keep isn't lost: about 3 px of blur
        // per buffer texel.
        const double sigmaPx = std::max(0.0, s.iBlur * m_scale);
        const int div = (int)Clamp(std::lround(sigmaPx / 3.0), 2, 16);
        const int bw = std::max(8, (int)std::lround((double)window.cx / div));
        const int bh = std::max(8, (int)std::lround((double)window.cy / div));
        if (!InitTargets(pDev, bw, bh)) {
            return false;
        }
        D3DSURFACE_DESC desc;
        if (FAILED(pVideo->GetLevelDesc(0, &desc)) || desc.Width == 0 || desc.Height == 0) {
            return false;
        }

        m_window = window;
        m_dst = dstRect;
        m_bPillar = bPillar;

        // Gradient and Plain borders are drawn straight from their colour: no passes needed
        if (s.iStyle == CRenderersSettings::FB_STYLE_GRADIENT || s.iStyle == CRenderersSettings::FB_STYLE_PLAIN) {
            m_lastKey.Empty();
            m_frameCount++;
            m_bReady = true;
            return true;
        }

        // Temporal smoothing: start fresh after any change, otherwise blend by elapsed time
        // (Smoothing % is what is kept per frame at 30 fps)
        CString key;
        key.Format(_T("%ld,%ld,%ld,%ld|%ldx%ld|%ld,%ld,%ld,%ld|%d,%d,%d,%d,%d,%d,%d,%d|%d"),
                   dstRect.left, dstRect.top, dstRect.right, dstRect.bottom, window.cx, window.cy,
                   srcRect.left, srcRect.top, srcRect.right, srcRect.bottom,
                   s.iBlur, s.iStrip, s.iBrightness, s.iContrast, s.iSaturation, s.iGamma, s.iSideCrop, s.iTBCrop,
                   s.iStyle);
        const LONGLONG now = (LONGLONG)GetTickCount64();
        float keep = 0;
        if (key == m_lastKey && m_lastTicks > 0) {
            const double dt = std::max(0.0, (now - m_lastTicks) / 1000.0);
            const double perFrame = Clamp(s.iSmoothing / 100.0, 0.0, 0.9);
            keep = perFrame > 0 ? (float)std::pow(perFrame, dt * 30.0) : 0.0f;
        }
        m_lastKey = key;
        m_lastTicks = now;
        m_frameCount++;

        const float W = (float)desc.Width, H = (float)desc.Height;
        float c[7][4] = {
            { (float)window.cx, (float)window.cy, 1.0f / window.cx, 1.0f / window.cy },
            { (float)dstRect.left, (float)dstRect.top, (float)dstRect.Width(), (float)dstRect.Height() },
            { srcRect.left / W, srcRect.top / H, srcRect.right / W, srcRect.bottom / H },
            { bPillar ? 1.0f : 0.0f, (float)Clamp(s.iStrip / 100.0, 0.02, 0.5), keep, 0 },
            { 0, 0, 0, 0 },
            { 0, 0, 0, 0 },
            { 0, 0, 0, 0 },
        };
        pDev->SetPixelShaderConstantF(0, &c[0][0], 7);
        SetStyleConstants(pDev, s);

        // 1. edges -> tex 0 (Frosty: stretched and mirrored; Clone: copied)
        if (!SetTarget(pDev, m_pTex[0])) {
            return false;
        }
        const bool clone = s.iStyle == CRenderersSettings::FB_STYLE_CLONE || s.iStyle == CRenderersSettings::FB_STYLE_CLONE_ZOOM;
        pDev->SetPixelShader(m_pPS[clone && m_pPS[PS_CLONE] ? PS_CLONE : PS_EDGES]);
        pDev->SetTexture(0, pVideo);
        DrawQuad(pDev, (float)bw, (float)bh, 0, 0, 1, 1, false);

        // 2. blur: horizontal and vertical, repeated. Each pass has sigma = 2 taps x 1.5 texels,
        //    and repeated passes add up in quadrature
        const double sigma = sigmaPx / div;                      // in buffer texels
        const int iters = sigma > 0 ? (int)Clamp(std::ceil(std::pow(sigma / 3.0, 2)), 1, 12) : 0;
        int src = 0, dst = 1;
        pDev->SetPixelShader(m_pPS[PS_BLUR]);
        for (int i = 0; i < 2 * iters; i++) {
            SetTarget(pDev, m_pTex[dst]);
            const bool horizontal = (i % 2) == 0;
            float step[4] = { 0, 0, horizontal ? 1.5f / bw : 0.0f, horizontal ? 0.0f : 1.5f / bh };
            pDev->SetPixelShaderConstantF(5, step, 1);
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

        pDev->SetPixelShader(nullptr);
        m_bReady = true;
        return true;
    }

    void CRenderer::SetToneConstants(IDirect3DDevice9* pDev, const Settings& s)
    {
        const float grain = s.iGrain > 0 ? (float)std::sqrt((double)s.iGrain) / 255.0f : 0.0f;
        const float seed = s.bGrainStatic ? 7.0f : (float)(m_frameCount % 997);
        float c[7][4] = {
            { (float)m_window.cx, (float)m_window.cy, 1.0f / m_window.cx, 1.0f / m_window.cy },
            { (float)m_dst.left, (float)m_dst.top, (float)m_dst.Width(), (float)m_dst.Height() },
            { 0, 0, 1, 1 },
            { m_bPillar ? 1.0f : 0.0f, 0, 0, seed },
            { s.iBrightness / 255.0f, s.iContrast / 100.0f, s.iSaturation / 100.0f, std::max(0.05f, s.iGamma / 100.0f) },
            { grain, 0, 0, 0 },
            { (float)(s.iFeather * m_scale), 0, 0, 0 },
        };
        pDev->SetPixelShaderConstantF(0, &c[0][0], 7);
        SetStyleConstants(pDev, s);
    }

    void CRenderer::SetStyleConstants(IDirect3DDevice9* pDev, const Settings& s)
    {
        auto rgb = [](int c, float out[4]) {
            out[0] = ((c >> 16) & 0xFF) / 255.0f;
            out[1] = ((c >> 8) & 0xFF) / 255.0f;
            out[2] = (c & 0xFF) / 255.0f;
            out[3] = 1.0f;
        };
        float c[3][4];
        c[0][0] = (float)s.iStyle;
        c[0][1] = (float)(std::max(0, s.iDivider) * m_scale);
        c[0][2] = s.iStyle == CRenderersSettings::FB_STYLE_CLONE_ZOOM ? 1.618f : 1.0f;
        c[0][3] = 0;
        rgb(s.iBorderColor, c[1]);
        rgb(s.iDividerColor, c[2]);
        pDev->SetPixelShaderConstantF(7, &c[0][0], 3);
    }

    void CRenderer::DrawBorder(IDirect3DDevice9* pDev, const Settings& s)
    {
        if (!m_bReady) {
            return;
        }
        SetToneConstants(pDev, s);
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
        SetToneConstants(pDev, s);
        pDev->SetPixelShader(m_pPS[PS_FEATHER]);
        pDev->SetTexture(0, m_pTex[2]);
        DrawQuad(pDev, (float)m_window.cx, (float)m_window.cy, 0, 0, 1, 1, true);
        pDev->SetPixelShader(nullptr);
    }
}
