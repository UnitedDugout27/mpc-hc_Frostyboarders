/*
 * (C) 2003-2006 Gabest
 * (C) 2006-2018 see Authors.txt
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
#include "RenderersSettings.h"
#include <VersionHelpers.h>
#include <algorithm>
#include <cmath>
#include <mpc-hc_config.h>
#include <d3d9.h>
#include "d3dx9/d3dx9.h"

void CRenderersSettings::CAdvRendererSettings::SetDefault()
{
    bVMR9AlterativeVSync              = false;
    iVMR9VSyncOffset                  = 0;
    bVMR9VSyncAccurate                = false;
    bVMR9FullscreenGUISupport         = false;
    bVMR9VSync                        = false;
    bVMR9FullFloatingPointProcessing  = false;
    bVMR9HalfFloatingPointProcessing  = false;
    bVMR9ColorManagementEnable        = false;
    iVMR9ColorManagementInput         = VIDEO_SYSTEM_UNKNOWN;
    iVMR9ColorManagementAmbientLight  = AMBIENT_LIGHT_BRIGHT;
    iVMR9ColorManagementIntent        = COLOR_RENDERING_INTENT_PERCEPTUAL;
    bVMRDisableDesktopComposition     = false;
    bVMRFlushGPUBeforeVSync           = true;
    bVMRFlushGPUAfterPresent          = true;
    bVMRFlushGPUWait                  = false;
    bEVRHighColorResolution           = false;
    bEVRForceInputHighColorResolution = false;
    bEVREnableFrameTimeCorrection     = false;
    iEVROutputRange                   = 0;
    bHLGToSDR                         = true;
    bSynchronizeVideo                 = false;
    bSynchronizeDisplay               = false;
    bSynchronizeNearest               = true;
    iLineDelta                        = 0;
    iColumnDelta                      = 0;
    fCycleDelta                       = 0.0012;
    fTargetSyncOffset                 = 12.0;
    fControlLimit                     = 2.0;
    bCacheShaders                     = false;
    bDesktopSizeBackBuffer            = false;
}

void CRenderersSettings::CFrostySettings::SetDefault()
{
    bEnabled      = true;
    iBlur         = 0;
    iStrip        = 25;
    iSmoothing    = 50;
    iFeather      = 0;
    iBrightness   = 0;
    iContrast     = 100;
    iSaturation   = 85;
    iGamma        = 100;
    iGrain        = 5;
    bGrainStatic  = true;
    iSideCrop     = 0;
    iTBCrop       = 0;
    bBarsDetect   = true;
    bBarsScene    = false;
    iBarsDarkness = 40;
    iBarsCoverage = 50;
    iBarsSamples  = 12;
    iCropLeft = iCropTop = iCropRight = iCropBottom = 0;
    iStyle        = FB_STYLE_FROSTY;
    iBorderColor  = 0x000000;
    iDivider      = 0;
    iDividerColor = 0x000000;
    bAutoTone     = true;
    iDownscale    = 0;
}

namespace
{
    using FS = CRenderersSettings::CFrostySettings;
    struct FrostyIntField { LPCTSTR name; int FS::* field; };
    struct FrostyBoolField { LPCTSTR name; bool FS::* field; };

    const FrostyIntField s_frostyInts[] = {
        { _T("Blur"), &FS::iBlur }, { _T("Strip"), &FS::iStrip }, { _T("Smoothing"), &FS::iSmoothing },
        { _T("Feather"), &FS::iFeather }, { _T("Brightness"), &FS::iBrightness }, { _T("Contrast"), &FS::iContrast },
        { _T("Saturation"), &FS::iSaturation }, { _T("Gamma"), &FS::iGamma }, { _T("Grain"), &FS::iGrain },
        { _T("SideCrop"), &FS::iSideCrop }, { _T("TBCrop"), &FS::iTBCrop }, { _T("BarsDarkness"), &FS::iBarsDarkness },
        { _T("BarsCoverage"), &FS::iBarsCoverage }, { _T("BarsSamples"), &FS::iBarsSamples },
        { _T("CropLeft"), &FS::iCropLeft }, { _T("CropTop"), &FS::iCropTop }, { _T("CropRight"), &FS::iCropRight },
        { _T("CropBottom"), &FS::iCropBottom }, { _T("Style"), &FS::iStyle }, { _T("BorderColor"), &FS::iBorderColor },
        { _T("Divider"), &FS::iDivider }, { _T("DividerColor"), &FS::iDividerColor },
    };
    const FrostyBoolField s_frostyBools[] = {
        { _T("Enabled"), &FS::bEnabled }, { _T("GrainStatic"), &FS::bGrainStatic }, { _T("BarsDetect"), &FS::bBarsDetect },
        { _T("AutoTone"), &FS::bAutoTone }, { _T("BarsScene"), &FS::bBarsScene },
    };
}

CString CRenderersSettings::CFrostySettings::ToString() const
{
    CString out, item;
    for (const auto& f : s_frostyBools) {
        item.Format(_T("%s=%d;"), f.name, (this->*(f.field)) ? 1 : 0);
        out += item;
    }
    for (const auto& f : s_frostyInts) {
        item.Format(_T("%s=%d;"), f.name, this->*(f.field));
        out += item;
    }
    return out;
}

void CRenderersSettings::CFrostySettings::FromString(LPCTSTR str)
{
    CString s(str);
    int pos = 0;
    for (CString token = s.Tokenize(_T(";"), pos); pos >= 0; token = s.Tokenize(_T(";"), pos)) {
        const int eq = token.Find(_T('='));
        if (eq <= 0) {
            continue;
        }
        const CString name = token.Left(eq).Trim();
        const int value = _ttoi(token.Mid(eq + 1));
        for (const auto& f : s_frostyBools) {
            if (name.CompareNoCase(f.name) == 0) {
                this->*(f.field) = value != 0;
            }
        }
        for (const auto& f : s_frostyInts) {
            if (name.CompareNoCase(f.name) == 0) {
                this->*(f.field) = value;
            }
        }
    }
}

void CRenderersSettings::CFrostySettings::CopyLook(const CFrostySettings& from)
{
    iStyle = from.iStyle;
    iBlur = from.iBlur;
    iStrip = from.iStrip;
    iSmoothing = from.iSmoothing;
    iFeather = from.iFeather;
    iBrightness = from.iBrightness;
    iContrast = from.iContrast;
    iSaturation = from.iSaturation;
    iGamma = from.iGamma;
    iGrain = from.iGrain;
    bGrainStatic = from.bGrainStatic;
    iBorderColor = from.iBorderColor;
    iDivider = from.iDivider;
    iDividerColor = from.iDividerColor;
    bAutoTone = from.bAutoTone;
}

/////////////////////////////////////////////////////////////////////////////
// CRenderersData construction

CRenderersData::CRenderersData()
    : m_hD3DX9Dll(nullptr)
    , m_nDXSdkRelease(D3DX_SDK_VERSION)
    , m_bTearingTest(false)
    , m_iDisplayStats(0)
    , m_bResetStats(false)
      // Don't disable hardware features before initializing a renderer
    , m_bFP16Support(true)
    , m_bFP32Support(true)
    , m_b10bitSupport(true)
{
    QueryPerformanceFrequency(&llPerfFrequency);
}

LONGLONG CRenderersData::GetPerfCounter() const
{
    LARGE_INTEGER i64Ticks100ns;

    QueryPerformanceCounter(&i64Ticks100ns);
    return llMulDiv(i64Ticks100ns.QuadPart, 10000000, llPerfFrequency.QuadPart, 0);
}

HINSTANCE CRenderersData::GetD3X9Dll()
{
    // D3DX9 v43 is the latest available and will not get any update. We support only this specific version.
    static_assert(D3DX_SDK_VERSION == MPC_DX_SDK_NUMBER, "Different D3DX9 version?");
    if (m_hD3DX9Dll == nullptr) {
        m_strD3DX9Version.Format(_T("d3dx9_%u.dll"), D3DX_SDK_VERSION);
        m_hD3DX9Dll = LoadLibrary(m_strD3DX9Version);
    }

    return m_hD3DX9Dll;
}

CFrostyDownscaleStatus g_FrostyDownscale;

CSize FrostyDownscaleSize(CSize in, int lines)
{
    const int shortSide = std::min(in.cx, in.cy);
    if (lines <= 0 || shortSide <= lines) {
        return in;
    }
    const double f = (double)lines / shortSide;
    return CSize(std::max(1, (int)std::lround(in.cx * f)), std::max(1, (int)std::lround(in.cy * f)));
}
