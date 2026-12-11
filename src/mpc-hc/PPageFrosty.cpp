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
#include "mplayerc.h"
#include "MainFrm.h"
#include "PPageFrosty.h"

// One numeric setting: its edit box, spin, range and field
struct FrostyNumber {
    UINT edit, spin;
    int lo, hi;
    int CRenderersSettings::CFrostySettings::* field;
};

static const FrostyNumber s_numbers[] = {
    { IDC_FB_BLUR,     IDC_FB_BLUR_SPIN,     10, 300, &CRenderersSettings::CFrostySettings::iBlur },
    { IDC_FB_STRIP,    IDC_FB_STRIP_SPIN,     5,  50, &CRenderersSettings::CFrostySettings::iStrip },
    { IDC_FB_SMOOTH,   IDC_FB_SMOOTH_SPIN,    0,  90, &CRenderersSettings::CFrostySettings::iSmoothing },
    { IDC_FB_FEATHER,  IDC_FB_FEATHER_SPIN,   0, 540, &CRenderersSettings::CFrostySettings::iFeather },
    { IDC_FB_BRIGHT,   IDC_FB_BRIGHT_SPIN,  -50,  50, &CRenderersSettings::CFrostySettings::iBrightness },
    { IDC_FB_CONTRAST, IDC_FB_CONTRAST_SPIN, 50, 150, &CRenderersSettings::CFrostySettings::iContrast },
    { IDC_FB_SAT,      IDC_FB_SAT_SPIN,       0, 150, &CRenderersSettings::CFrostySettings::iSaturation },
    { IDC_FB_GAMMA,    IDC_FB_GAMMA_SPIN,    50, 200, &CRenderersSettings::CFrostySettings::iGamma },
    { IDC_FB_GRAIN,    IDC_FB_GRAIN_SPIN,     0,  20, &CRenderersSettings::CFrostySettings::iGrain },
    { IDC_FB_DARK,     IDC_FB_DARK_SPIN,     16,  80, &CRenderersSettings::CFrostySettings::iBarsDarkness },
    { IDC_FB_COVER,    IDC_FB_COVER_SPIN,    10, 100, &CRenderersSettings::CFrostySettings::iBarsCoverage },
    { IDC_FB_SAMPLES,  IDC_FB_SAMPLES_SPIN,   4,  32, &CRenderersSettings::CFrostySettings::iBarsSamples },
    { IDC_FB_CROPL,    IDC_FB_CROPL_SPIN,     0, 400, &CRenderersSettings::CFrostySettings::iCropLeft },
    { IDC_FB_CROPT,    IDC_FB_CROPT_SPIN,     0, 400, &CRenderersSettings::CFrostySettings::iCropTop },
    { IDC_FB_CROPR,    IDC_FB_CROPR_SPIN,     0, 400, &CRenderersSettings::CFrostySettings::iCropRight },
    { IDC_FB_CROPB,    IDC_FB_CROPB_SPIN,     0, 400, &CRenderersSettings::CFrostySettings::iCropBottom },
};

const int CPPageFrosty::CropPresets[7] = { 0, 100, 75, 50, 45, 30, 25 };

int CPPageFrosty::CropPresetIndex(int value)
{
    for (int i = 0; i < _countof(CropPresets); i++) {
        if (CropPresets[i] == value) {
            return i;
        }
    }
    return 0;
}

CString CPPageFrosty::CropPresetName(int value)
{
    if (value <= 0) {
        return _T("Disabled");
    }
    if (value >= 100) {
        return _T("To screen");
    }
    CString s;
    s.Format(_T("%d%%"), value);
    return s;
}

void CPPageFrosty::ApplyLive()
{
    if (CMainFrame* pMainFrame = AfxGetMainFrame()) {
        pMainFrame->RepaintVideo();
    }
}

IMPLEMENT_DYNAMIC(CPPageFrosty, CMPCThemePPageBase)

CPPageFrosty::CPPageFrosty()
    : CMPCThemePPageBase(CPPageFrosty::IDD, CPPageFrosty::IDD)
{
}

BEGIN_MESSAGE_MAP(CPPageFrosty, CMPCThemePPageBase)
    ON_CONTROL_RANGE(EN_CHANGE, IDC_FB_ENABLED, IDC_FB_CROPB_SPIN, OnControlChanged)
    ON_CONTROL_RANGE(BN_CLICKED, IDC_FB_ENABLED, IDC_FB_BARS, OnControlChanged)
    ON_CONTROL_RANGE(CBN_SELCHANGE, IDC_FB_SIDECROP, IDC_FB_TBCROP, OnControlChanged)
    ON_BN_CLICKED(IDC_FB_RESET, OnReset)
END_MESSAGE_MAP()

void CPPageFrosty::SetupSpin(UINT spinId, int lo, int hi)
{
    SendDlgItemMessage(spinId, UDM_SETRANGE32, (WPARAM)lo, (LPARAM)hi);
}

BOOL CPPageFrosty::OnInitDialog()
{
    // The spin controls fill their edit boxes while the page is being created (before this
    // runs) and again when their ranges are set. Those are not changes by the user, so
    // nothing is taken from the controls until the settings have been loaded into them.
    m_bReady = false;
    m_bLoading = true;
    __super::OnInitDialog();

    m_original = AfxGetAppSettings().m_RenderersSettings.m_Frosty;

    for (const auto& n : s_numbers) {
        SetupSpin(n.spin, n.lo, n.hi);
    }
    for (UINT id : { (UINT)IDC_FB_SIDECROP, (UINT)IDC_FB_TBCROP }) {
        for (int v : CropPresets) {
            SendDlgItemMessage(id, CB_ADDSTRING, 0, (LPARAM)(LPCTSTR)CropPresetName(v));
        }
    }

    ToControls(m_original);
    UpdateNote();
    m_bLoading = false;
    m_bReady = true;
    return TRUE;
}

void CPPageFrosty::ToControls(const CRenderersSettings::CFrostySettings& s)
{
    const bool wasLoading = m_bLoading;
    m_bLoading = true;
    CheckDlgButton(IDC_FB_ENABLED, s.bEnabled ? BST_CHECKED : BST_UNCHECKED);
    CheckDlgButton(IDC_FB_GRAINSTATIC, s.bGrainStatic ? BST_CHECKED : BST_UNCHECKED);
    CheckDlgButton(IDC_FB_BARS, s.bBarsDetect ? BST_CHECKED : BST_UNCHECKED);
    for (const auto& n : s_numbers) {
        SetDlgItemInt(n.edit, s.*(n.field), TRUE);
    }
    SendDlgItemMessage(IDC_FB_SIDECROP, CB_SETCURSEL, CropPresetIndex(s.iSideCrop));
    SendDlgItemMessage(IDC_FB_TBCROP, CB_SETCURSEL, CropPresetIndex(s.iTBCrop));
    for (const auto& n : s_numbers) {            // keep each spin's position in step with its box
        SendDlgItemMessage(n.spin, UDM_SETPOS32, 0, (LPARAM)(s.*(n.field)));
    }
    m_bLoading = wasLoading;
}

void CPPageFrosty::FromControls(CRenderersSettings::CFrostySettings& s)
{
    s.bEnabled = IsDlgButtonChecked(IDC_FB_ENABLED) == BST_CHECKED;
    s.bGrainStatic = IsDlgButtonChecked(IDC_FB_GRAINSTATIC) == BST_CHECKED;
    s.bBarsDetect = IsDlgButtonChecked(IDC_FB_BARS) == BST_CHECKED;
    for (const auto& n : s_numbers) {
        BOOL ok = FALSE;
        int v = (int)GetDlgItemInt(n.edit, &ok, TRUE);
        if (ok) {                           // a half-typed number keeps the last good value
            s.*(n.field) = std::max(n.lo, std::min(n.hi, v));
        }
    }
    int side = (int)SendDlgItemMessage(IDC_FB_SIDECROP, CB_GETCURSEL);
    int tb = (int)SendDlgItemMessage(IDC_FB_TBCROP, CB_GETCURSEL);
    if (side >= 0 && side < _countof(CropPresets)) {
        s.iSideCrop = CropPresets[side];
    }
    if (tb >= 0 && tb < _countof(CropPresets)) {
        s.iTBCrop = CropPresets[tb];
    }
}

void CPPageFrosty::OnControlChanged(UINT /*nID*/)
{
    if (!m_bReady || m_bLoading || !GetSafeHwnd()) {
        return;
    }
    FromControls(AfxGetAppSettings().m_RenderersSettings.m_Frosty);   // live: the renderer reads these every frame
    SetModified();
    ApplyLive();
}

void CPPageFrosty::OnReset()
{
    CRenderersSettings::CFrostySettings defaults;
    ToControls(defaults);
    AfxGetAppSettings().m_RenderersSettings.m_Frosty = defaults;
    SetModified();
    ApplyLive();
}

BOOL CPPageFrosty::OnApply()
{
    if (!m_bReady) {
        return __super::OnApply();
    }
    CRenderersSettings::CFrostySettings& s = AfxGetAppSettings().m_RenderersSettings.m_Frosty;
    FromControls(s);
    m_original = s;                         // Cancel after Apply keeps what was applied
    ApplyLive();
    return __super::OnApply();
}

void CPPageFrosty::OnCancel()
{
    if (!m_bReady) {
        __super::OnCancel();
        return;
    }
    AfxGetAppSettings().m_RenderersSettings.m_Frosty = m_original;
    ApplyLive();
    __super::OnCancel();
}

void CPPageFrosty::UpdateNote()
{
    const int renderer = AfxGetAppSettings().iDSVideoRendererType;
    const bool supported = renderer == VIDRNDT_DS_EVR_CUSTOM || renderer == VIDRNDT_DS_VMR9RENDERLESS;
    CString note;
    note = _T("FrostyBorders fills the borders around the picture with its own edges, blurred. ")
           _T("Changes show at once on the video behind this window.\n\n");
    if (supported) {
        note += _T("Video renderer: OK.");
    } else {
        note += _T("FrostyBorders needs the \"Enhanced Video Renderer (custom presenter)\". ")
                _T("Choose it in Playback > Output, then reopen the video.");
    }
    note += _T("\n\nHotkeys: Player > Keys, search for \"FrostyBorders\".");
    SetDlgItemText(IDC_FB_NOTE, note);
}
