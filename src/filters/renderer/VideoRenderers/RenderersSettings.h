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
        int     iBlur;          // blur radius, pixels at 1080 lines (10..300)
        int     iStrip;         // % of the picture stretched into each border (5..50)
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
        int     iBarsDarkness;  // BB_DARKNESS, video level (16 = black)
        int     iBarsCoverage;  // BB_COVERAGE %
        int     iBarsSamples;   // clear frames measured before the result is locked
        int     iCropLeft, iCropTop, iCropRight, iCropBottom;   // manual crops, video pixels

        void    SetDefault();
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
