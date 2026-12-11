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

#pragma once

// FrostyBorders, built into the EVR-CP / VMR-9 (renderless) renderers.
//
// The borders around the picture (pillarbox or letterbox) are filled with the picture's
// own edges, stretched outwards and blurred, like the FrostyBorders AviSynth script:
//   1. edges    - small buffer (1/16 of the window): picture + its edge strips mirrored outwards
//   2. blur     - gamma-aware Gaussian, repeated until it is as strong as the Blur setting
//   3. temporal - blended with the previous frame's border (temporal smoothing)
//   4. border   - drawn over the whole window with the tone settings and grain; the picture
//                 is then drawn on top by the normal resizer, and an optional feather fades
//                 the border over the picture's edge.
//
// The layout (what part of the video is shown, and where) follows the same rules as the
// script: manual crops, black bars detection, then SIDE_CROP (bottom only) and TB_CROP
// (left and right evenly), and the result is fitted to the window.

#include <d3d9.h>
#include <atlbase.h>
#include <vector>
#include "RenderersSettings.h"

class CPixelShaderCompiler;

namespace FrostyBorders
{
    using Settings = CRenderersSettings::CFrostySettings;

    // Where the picture goes in the window, and which part of the video it shows.
    struct Layout {
        double u0 = 0, v0 = 0, u1 = 1, v1 = 1;    // shown part of the video, fractions (top-left origin)
        double x = 0, y = 0, w = 0, h = 0;        // picture rectangle in the window, pixels
        bool pillar = true;                       // true: borders left/right, false: top/bottom
    };

    // vw, vh: video size in pixels; par: pixel aspect ratio; sw, sh: window size.
    // bars: black bars as fractions {left, top, right, bottom}, or nullptr.
    Layout ComputeLayout(int vw, int vh, double par, int sw, int sh, const Settings& s, const float* bars);

    // Black bars baked into the video, measured on sample frames (same method as FBHelper's
    // FBDetectBars): a line counts as bar when its mean is at or below the darkness threshold,
    // a side only counts when the bar ends in a sharp step, all-black frames are skipped, and
    // per side the result is the biggest bar found in at least `coverage` % of the clear frames.
    class CBarDetector
    {
    public:
        // thr and jump on the same 0..255 scale as the luma values
        void Reset(int thr, int jump, int coverage);
        bool AddFrame(const std::vector<int>& luma, int w, int h);   // false if black all over
        int  ClearFrames() const { return (int)m_samples.size(); }
        void Result(float out[4]) const;
        static bool Scan(const std::vector<int>& y, int w, int h, int thr, int jump, int out[4]);

    private:
        struct Sample { int side[4]; int w, h; };
        std::vector<Sample> m_samples;
        int m_thr = 0, m_jump = 0, m_coverage = 50;
    };

    class CRenderer
    {
    public:
        CRenderer() = default;
        ~CRenderer() { Release(); }

        void Release();                 // frees every Direct3D object (device reset / cleanup)
        void ResetDetection();          // a new video: measure its black bars again

        // Black bars found so far (fractions), or nullptr when there are none yet.
        const float* Bars() const { return m_bHaveBars ? m_bars : nullptr; }

        // Measures a frame now and then for black bars. pVideo: the decoded frame,
        // visible: its visible part in texture pixels. Returns true if the result changed.
        bool SampleBars(IDirect3DDevice9* pDev, IDirect3DTexture9* pVideo, const CSize& visible,
                        const Settings& s, bool bLimitedRange);

        // Passes 1-3. Call before the screen-space pass (changes the render target).
        // srcRect: shown part of pVideo in texture pixels; dstRect: picture in the window.
        bool Prepare(IDirect3DDevice9* pDev, CPixelShaderCompiler* pPSC, DWORD psVersion,
                     IDirect3DTexture9* pVideo, const CRect& srcRect, const CRect& dstRect,
                     const CSize& window, bool bPillar, const Settings& s);

        // Pass 4, into the current render target: the border over the whole window.
        void DrawBorder(IDirect3DDevice9* pDev, const Settings& s);

        // After the picture is drawn: fades the border over its edges (if Feather > 0).
        void DrawFeather(IDirect3DDevice9* pDev, const Settings& s);

    private:
        bool InitShaders(IDirect3DDevice9* pDev, CPixelShaderCompiler* pPSC, DWORD psVersion);
        bool InitTargets(IDirect3DDevice9* pDev, int bw, int bh);
        void SetToneConstants(IDirect3DDevice9* pDev, const Settings& s);
        void SetStyleConstants(IDirect3DDevice9* pDev, const Settings& s);

        enum { PS_EDGES, PS_BLUR, PS_TEMPORAL, PS_BORDER, PS_FEATHER, PS_CLONE, PS_COUNT };
        CComPtr<IDirect3DPixelShader9> m_pPS[PS_COUNT];
        bool m_bShadersFailed = false;

        CComPtr<IDirect3DTexture9> m_pTex[4];     // blur ping-pong A, B; temporal previous, current
        int m_bw = 0, m_bh = 0;
        bool m_bTargetsFailed = false;

        // State of the last prepared frame, for DrawBorder/DrawFeather
        CSize m_window;
        CRect m_dst;
        bool m_bPillar = true;
        double m_scale = 1.0;
        bool m_bReady = false;

        // Temporal smoothing
        LONGLONG m_lastTicks = 0;
        CString m_lastKey;
        unsigned m_frameCount = 0;

        // Black bars detection
        CBarDetector m_detector;
        bool m_bDetectorInit = false;
        bool m_bLocked = false;
        bool m_bHaveBars = false;
        float m_bars[4] = {};
        LONGLONG m_nextSampleTicks = 0;
        double m_lastSignature = -1;
        CSize m_sampleSize;
        CComPtr<IDirect3DSurface9> m_pSampleRT, m_pSampleSys;
        CString m_detectKey;
    };
}
