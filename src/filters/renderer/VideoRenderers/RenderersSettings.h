/*
 * (C) 2003-2006 Gabest
 * (C) 2006-2017 see Authors.txt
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

#include "../../../SubPic/SubPicQueueSettings.h"

enum {
    WM_REARRANGERENDERLESS = WM_APP + 1,
    WM_RESET_DEVICE
};

#define WM_MYMOUSELAST WM_XBUTTONDBLCLK

enum {
    VIDRNDT_AP_SURFACE,
    VIDRNDT_AP_TEXTURE2D,
    VIDRNDT_AP_TEXTURE3D
};

enum VideoSystem {
    VIDEO_SYSTEM_UNKNOWN,
    VIDEO_SYSTEM_HDTV,
    VIDEO_SYSTEM_SDTV_NTSC,
    VIDEO_SYSTEM_SDTV_PAL
};

enum AmbientLight {
    AMBIENT_LIGHT_BRIGHT,
    AMBIENT_LIGHT_DIM,
    AMBIENT_LIGHT_DARK
};

enum ColorRenderingIntent {
    COLOR_RENDERING_INTENT_PERCEPTUAL,
    COLOR_RENDERING_INTENT_RELATIVE_COLORIMETRIC,
    COLOR_RENDERING_INTENT_SATURATION,
    COLOR_RENDERING_INTENT_ABSOLUTE_COLORIMETRIC
};

class CRenderersSettings
{

public:
    bool fResetDevice;

    class CAdvRendererSettings
    {
    public:
        CAdvRendererSettings() { SetDefault(); }

        bool    bVMR9AlterativeVSync;
        int     iVMR9VSyncOffset;
        bool    bVMR9VSyncAccurate;
        bool    bVMR9FullscreenGUISupport;
        bool    bVMR9VSync;
        bool    bVMR9FullFloatingPointProcessing;
        bool    bVMR9HalfFloatingPointProcessing;
        bool    bVMR9ColorManagementEnable;
        int     iVMR9ColorManagementInput;
        int     iVMR9ColorManagementAmbientLight;
        int     iVMR9ColorManagementIntent;
        bool    bVMRDisableDesktopComposition;
        bool    bVMRFlushGPUBeforeVSync;
        bool    bVMRFlushGPUAfterPresent;
        bool    bVMRFlushGPUWait;
        bool    bDesktopSizeBackBuffer;

        // EVR
        bool    bEVRHighColorResolution;
        bool    bEVRForceInputHighColorResolution;
        bool    bEVREnableFrameTimeCorrection;
        int     iEVROutputRange;

        // SyncRenderer settings
        bool    bSynchronizeVideo;
        bool    bSynchronizeDisplay;
        bool    bSynchronizeNearest;
        int     iLineDelta;
        int     iColumnDelta;
        double  fCycleDelta;
        double  fTargetSyncOffset;
        double  fControlLimit;

        // Other settings
        bool    bCacheShaders;
        bool    bHLGToSDR;      // EVR-CP/Sync: show HLG (HDR) video with SDR colours
        CString sShaderCachePath;

        void    SetDefault();
    };

    CAdvRendererSettings m_AdvRendSets;

    // FrostyBorders: blurred, stretched copies of the picture's edges fill the borders,
    // with SVP-style crop presets and black bars detection (EVR-CP / VMR-9 renderless).
    class CFrostySettings
    {
    public:
        CFrostySettings() { SetDefault(); }

        bool    bEnabled;       // off = normal MPC-HC behaviour
        int     iBlur;          // blur (FastBlur sigma) at 1080 lines; 0 = the script's automatic blur
        int     iStrip;         // Frosty: % of the picture taken from each edge (the script uses 25)
        int     iSmoothing;     // temporal smoothing % (0..90)
        int     iFeather;       // fade over the picture edge, pixels at 1080 lines (0..540)
        int     iBrightness;    // -50..50 (0-255 scale)
        int     iContrast;      // % (50..150)
        int     iSaturation;    // % (0..150)
        int     iGamma;         // x100 (50..200)
        int     iGrain;         // 0..20, like AddGrainC var
        bool    bGrainStatic;
        int     iSideCrop;      // SIDE_CROP %: 0 = off, 100 = to screen. Crops the bottom only
        int     iTBCrop;        // TB_CROP %: 0 = off, 100 = to screen. Crops left and right evenly
        bool    bBarsDetect;    // black bars detection
        bool    bBarsScene;     // false: one crop for the whole video (frames checked when it opens);
                                // true: scene by scene, following the picture while it plays
        int     iBarsDarkness;  // BB_DARKNESS, video level (16 = black)
        int     iBarsCoverage;  // BB_COVERAGE %
        int     iBarsSamples;   // clear frames measured before the result is locked
        int     iCropLeft, iCropTop, iCropRight, iCropBottom;   // manual crops, video pixels
        int     iStyle;         // FB_STYLE_*: what fills the borders
        int     iBorderColor;   // RGB 0xRRGGBB: colour for the Gradient and Plain styles
        int     iDivider;       // BDivider: line between picture and border, pixels at 1080 lines (0 = none)
        int     iDividerColor;  // RGB 0xRRGGBB
        bool    bAutoTone;      // use the script's defaults for tone, grain and smoothing (per style and border side)
        int     iDownscale;     // 0 = off, else the frame is scaled down to this many lines (1080, 720, 540, 480)
                                // before the borders and the resizer. Not part of profiles.

        void    SetDefault();

        // "Name=value;..." for profiles. FromString leaves fields it doesn't find unchanged.
        CString ToString() const;
        void    FromString(LPCTSTR str);
        // Copies only how the borders look (style, blur, tone, grain, divider), not crops or detection
        void    CopyLook(const CFrostySettings& from);
    };

    enum {
        FB_STYLE_FROSTY = 0,    // stretched, heavily blurred edges (FrostyBorders default)
        FB_STYLE_CLONE,         // the picture's own edge, copied out and lightly blurred (Clone=1)
        FB_STYLE_CLONE_ZOOM,    // the edge copy enlarged 1.618x, softer (Clone=3)
        FB_STYLE_GRADIENT,      // colour fading to black (FrostyGradient)
        FB_STYLE_PLAIN,         // plain colour (Plain)
        FB_STYLE_FROSTY2,       // Frosty with 4x the blur (Frosty2)
        FB_STYLE_COUNT
    };

    CFrostySettings m_Frosty;

    int         iAPSurfaceUsage;
    int         iDX9Resizer;
    bool        fVMR9MixerMode;
    int         iEvrBuffers;

    SubPicQueueSettings subPicQueueSettings;

    int         subPicVerticalShift;
    double      fontScaleOverride;
    int         iSubGlyphCacheMB = 64;

    CString     D3D9RenderDevice;
    void        UpdateData(bool fSave);
};

class CRenderersData
{
    HINSTANCE     m_hD3DX9Dll;
    const UINT    m_nDXSdkRelease;
    LARGE_INTEGER llPerfFrequency;

public:
    CRenderersData();

    bool        m_bTearingTest;
    int         m_iDisplayStats;
    bool        m_bResetStats;  // Set to reset the presentation statistics
    CString     m_strD3DX9Version;

    // Hardware feature support
    bool        m_bFP16Support;
    bool        m_bFP32Support;
    bool        m_b10bitSupport;
    CString     m_strDXVAInfo;

    LONGLONG    GetPerfCounter() const;
    HINSTANCE   GetD3X9Dll();
    UINT        GetDXSdkRelease() const { return m_nDXSdkRelease; };
};

extern CRenderersData*      GetRenderersData();
extern CRenderersSettings&  GetRenderersSettings();

extern bool LoadResource(UINT resid, CStringA& str, LPCTSTR restype);

#include <atltypes.h>

// FrostyBorders Downscale: what the renderer did with the last frame it drew. Written by the
// renderer, read by the menus and Options to show it.
struct CFrostyDownscaleStatus {
    volatile LONG inW = 0, inH = 0;     // the video's rectangle (after cropping), 0 = nothing drawn yet
    volatile LONG outW = 0, outH = 0;   // the size it was drawn from (the same as in = not downscaled)
    volatile LONG lines = 0;            // the Downscale setting in use for that frame
};
extern CFrostyDownscaleStatus g_FrostyDownscale;
// The size Downscale makes of a video rectangle: the short side brought down to lines, aspect kept;
// in itself when it is already that small (or lines is 0).
extern CSize FrostyDownscaleSize(CSize in, int lines);
