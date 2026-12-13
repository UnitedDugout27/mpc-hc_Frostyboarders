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
#include "FrostyProfiles.h"
#include "FrostyCommands.h"

// One numeric setting: its edit box, spin, range and field
struct FrostyNumber {
    UINT edit, spin;
    int lo, hi;
    int CRenderersSettings::CFrostySettings::* field;
};

static const FrostyNumber s_numbers[] = {
    { IDC_FB_BLUR,     IDC_FB_BLUR_SPIN,      0, 300, &CRenderersSettings::CFrostySettings::iBlur },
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
    { IDC_FB_DIVIDER,  IDC_FB_DIVIDER_SPIN,   0,  40, &CRenderersSettings::CFrostySettings::iDivider },
};

static const LPCTSTR s_styleNames[CRenderersSettings::FB_STYLE_COUNT] = {
    _T("Frosty (blurred, stretched edges)"),
    _T("Clone (the picture's own edges)"),
    _T("Clone, zoomed"),
    _T("Colour gradient"),
    _T("Plain colour"),
    _T("Frosty2 (4x the blur)"),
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
    ON_CONTROL(EN_CHANGE, IDC_FB_DIVIDER, OnDividerChanged)
    ON_CBN_SELCHANGE(IDC_FB_STYLE, OnStyleChanged)
    ON_CBN_SELCHANGE(IDC_FB_DOWNSCALE, OnDownscaleChanged)
    ON_CBN_SELCHANGE(IDC_FB_BARSMODE, OnBarsModeChanged)
    ON_BN_CLICKED(IDC_FB_AUTOTONE, OnAutoToneChanged)
    ON_CBN_SELCHANGE(IDC_FB_PROFILE, OnProfileSelected)
    ON_BN_CLICKED(IDC_FB_PROFILE_SAVE, OnProfileSave)
    ON_BN_CLICKED(IDC_FB_PROFILE_DEL, OnProfileDelete)
    ON_BN_CLICKED(IDC_FB_COLOR, OnBorderColor)
    ON_BN_CLICKED(IDC_FB_DIVCOLOR, OnDividerColor)
    ON_BN_CLICKED(IDC_FB_RESET, OnReset)
    ON_WM_TIMER()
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
    for (LPCTSTR name : s_styleNames) {
        SendDlgItemMessage(IDC_FB_STYLE, CB_ADDSTRING, 0, (LPARAM)name);
    }
    SendDlgItemMessage(IDC_FB_BARSMODE, CB_ADDSTRING, 0, (LPARAM)_T("Whole video"));
    SendDlgItemMessage(IDC_FB_BARSMODE, CB_ADDSTRING, 0, (LPARAM)_T("Scene by scene"));
    for (int lines : CFrostyCommands::DownscaleSizes) {
        SendDlgItemMessage(IDC_FB_DOWNSCALE, CB_ADDSTRING, 0, (LPARAM)(LPCTSTR)CFrostyCommands::DownscaleName(lines));
    }

    ToControls(m_original);
    FillProfiles();
    UpdateNote();
    SetTimer(1, 500, nullptr);          // keep the Downscale report current while the page is open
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
    SendDlgItemMessage(IDC_FB_BARSMODE, CB_SETCURSEL, s.bBarsScene ? 1 : 0);
    EnableBarsControls(s.bBarsDetect, s.bBarsScene);
    CheckDlgButton(IDC_FB_AUTOTONE, s.bAutoTone ? BST_CHECKED : BST_UNCHECKED);
    EnableToneControls(!s.bAutoTone);
    for (const auto& n : s_numbers) {
        SetDlgItemInt(n.edit, s.*(n.field), TRUE);
    }
    SendDlgItemMessage(IDC_FB_SIDECROP, CB_SETCURSEL, CropPresetIndex(s.iSideCrop));
    SendDlgItemMessage(IDC_FB_TBCROP, CB_SETCURSEL, CropPresetIndex(s.iTBCrop));
    SendDlgItemMessage(IDC_FB_STYLE, CB_SETCURSEL,
                       (s.iStyle >= 0 && s.iStyle < CRenderersSettings::FB_STYLE_COUNT) ? s.iStyle : 0);
    int ds = 0;
    for (int i = 0; i < _countof(CFrostyCommands::DownscaleSizes); i++) {
        if (CFrostyCommands::DownscaleSizes[i] == s.iDownscale) {
            ds = i;
        }
    }
    SendDlgItemMessage(IDC_FB_DOWNSCALE, CB_SETCURSEL, ds);
    m_borderColor = s.iBorderColor;
    m_dividerColor = s.iDividerColor;
    ShowColors();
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
    s.bBarsScene = SendDlgItemMessage(IDC_FB_BARSMODE, CB_GETCURSEL) == 1;
    EnableBarsControls(s.bBarsDetect, s.bBarsScene);
    s.bAutoTone = IsDlgButtonChecked(IDC_FB_AUTOTONE) == BST_CHECKED;
    EnableToneControls(!s.bAutoTone);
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
    int style = (int)SendDlgItemMessage(IDC_FB_STYLE, CB_GETCURSEL);
    if (style >= 0 && style < CRenderersSettings::FB_STYLE_COUNT) {
        s.iStyle = style;
    }
    int ds = (int)SendDlgItemMessage(IDC_FB_DOWNSCALE, CB_GETCURSEL);
    if (ds >= 0 && ds < _countof(CFrostyCommands::DownscaleSizes)) {
        s.iDownscale = CFrostyCommands::DownscaleSizes[ds];
    }
    s.iBorderColor = m_borderColor;
    s.iDividerColor = m_dividerColor;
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
    AfxGetAppSettings().strFrostyProfile.Empty();
    FillProfiles();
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

// Frames checked and coverage are for the whole-video mode only
void CPPageFrosty::EnableBarsControls(bool detect, bool scene)
{
    if (CWnd* w = GetDlgItem(IDC_FB_BARSMODE)) {
        w->EnableWindow(detect);
    }
    if (CWnd* w = GetDlgItem(IDC_FB_DARK)) {
        w->EnableWindow(detect);
    }
    if (CWnd* w = GetDlgItem(IDC_FB_DARK_SPIN)) {
        w->EnableWindow(detect);
    }
    for (UINT id : { (UINT)IDC_FB_COVER, (UINT)IDC_FB_COVER_SPIN, (UINT)IDC_FB_SAMPLES, (UINT)IDC_FB_SAMPLES_SPIN }) {
        if (CWnd* w = GetDlgItem(id)) {
            w->EnableWindow(detect && !scene);
        }
    }
}

// With "the script's defaults" on, these come from the style and border side instead
void CPPageFrosty::EnableToneControls(bool enable)
{
    for (UINT id : { (UINT)IDC_FB_BRIGHT, (UINT)IDC_FB_BRIGHT_SPIN, (UINT)IDC_FB_CONTRAST, (UINT)IDC_FB_CONTRAST_SPIN,
                     (UINT)IDC_FB_SAT, (UINT)IDC_FB_SAT_SPIN, (UINT)IDC_FB_GAMMA, (UINT)IDC_FB_GAMMA_SPIN,
                     (UINT)IDC_FB_GRAIN, (UINT)IDC_FB_GRAIN_SPIN, (UINT)IDC_FB_SMOOTH, (UINT)IDC_FB_SMOOTH_SPIN }) {
        if (CWnd* w = GetDlgItem(id)) {
            w->EnableWindow(enable);
        }
    }
}

// ---- Profiles ---------------------------------------------------------------------------------

void CPPageFrosty::FillProfiles()
{
    const bool wasLoading = m_bLoading;
    m_bLoading = true;
    SendDlgItemMessage(IDC_FB_PROFILE, CB_RESETCONTENT);
    for (int i = 0; i < FrostyProfiles::Count(); i++) {
        SendDlgItemMessage(IDC_FB_PROFILE, CB_ADDSTRING, 0, (LPARAM)(LPCTSTR)FrostyProfiles::DisplayName(i));
    }
    const int active = FrostyProfiles::ActiveIndex();
    SendDlgItemMessage(IDC_FB_PROFILE, CB_SETCURSEL, active);         // -1 clears the box
    if (active < 0) {
        SetDlgItemText(IDC_FB_PROFILE, _T(""));
    }
    GetDlgItem(IDC_FB_PROFILE_DEL)->EnableWindow(active >= 0 && !FrostyProfiles::IsTemplate(active));
    m_bLoading = wasLoading;
}

void CPPageFrosty::OnProfileSelected()
{
    if (!m_bReady || m_bLoading) {
        return;
    }
    const int index = (int)SendDlgItemMessage(IDC_FB_PROFILE, CB_GETCURSEL);
    if (index < 0 || index >= FrostyProfiles::Count()) {
        return;
    }
    // Pick up anything typed into the page first, so a template keeps the page's crops
    FromControls(AfxGetAppSettings().m_RenderersSettings.m_Frosty);
    FrostyProfiles::Apply(index);
    ToControls(AfxGetAppSettings().m_RenderersSettings.m_Frosty);
    GetDlgItem(IDC_FB_PROFILE_DEL)->EnableWindow(!FrostyProfiles::IsTemplate(index));
    SetModified();
    ApplyLive();
}

void CPPageFrosty::OnProfileSave()
{
    CString name;
    GetDlgItemText(IDC_FB_PROFILE, name);
    name.Trim();
    const int existing = FrostyProfiles::Find(name);
    if (name.IsEmpty() || FrostyProfiles::IsTemplate(existing)) {
        AfxMessageBox(_T("Type a name for the profile in the Profiles box first.\n\n")
                      _T("Templates can't be changed: give your version a new name."), MB_ICONINFORMATION);
        GetDlgItem(IDC_FB_PROFILE)->SetFocus();
        return;
    }
    if (existing >= 0) {
        CString q;
        q.Format(_T("Replace the profile \"%s\" with the current settings?"), (LPCTSTR)FrostyProfiles::Name(existing));
        if (AfxMessageBox(q, MB_YESNO | MB_ICONQUESTION) != IDYES) {
            return;
        }
    }
    FromControls(AfxGetAppSettings().m_RenderersSettings.m_Frosty);
    FrostyProfiles::SaveCurrent(name);
    FillProfiles();
    SetModified();
}

void CPPageFrosty::OnProfileDelete()
{
    const int index = (int)SendDlgItemMessage(IDC_FB_PROFILE, CB_GETCURSEL);
    if (index < 0 || FrostyProfiles::IsTemplate(index)) {
        return;
    }
    CString q;
    q.Format(_T("Delete the profile \"%s\"?"), (LPCTSTR)FrostyProfiles::Name(index));
    if (AfxMessageBox(q, MB_YESNO | MB_ICONQUESTION) != IDYES) {
        return;
    }
    FrostyProfiles::Delete(index);
    FillProfiles();
    SetModified();
}

// ---- Colours --------------------------------------------------------------------------------

static COLORREF ToColorRef(int rgb)
{
    return RGB((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
}

static int FromColorRef(COLORREF c)
{
    return (GetRValue(c) << 16) | (GetGValue(c) << 8) | GetBValue(c);
}

void CPPageFrosty::ShowColors()
{
    CString text;
    text.Format(_T("#%06X"), m_borderColor & 0xFFFFFF);
    SetDlgItemText(IDC_FB_COLOR, text);
    text.Format(_T("#%06X"), m_dividerColor & 0xFFFFFF);
    SetDlgItemText(IDC_FB_DIVCOLOR, text);
}

bool CPPageFrosty::PickColor(int& color)
{
    CColorDialog dlg(ToColorRef(color), CC_FULLOPEN | CC_RGBINIT, this);
    if (dlg.DoModal() != IDOK) {
        return false;
    }
    color = FromColorRef(dlg.GetColor());
    ShowColors();
    OnControlChanged(0);
    return true;
}

void CPPageFrosty::OnBorderColor()
{
    PickColor(m_borderColor);
}

void CPPageFrosty::OnDividerColor()
{
    PickColor(m_dividerColor);
}

// ---------------------------------------------------------------------------------------------

void CPPageFrosty::UpdateNote()
{
    const int renderer = AfxGetAppSettings().iDSVideoRendererType;
    const bool supported = renderer == VIDRNDT_DS_EVR_CUSTOM || renderer == VIDRNDT_DS_VMR9RENDERLESS;
    CString note;
    if (supported) {
        note = _T("Now: ") + CFrostyCommands::DownscaleReport(-1, true);   // the renderer's own report
    } else {
        note = _T("Needs EVR (custom presenter): Playback > Output.");
    }
    SetDlgItemText(IDC_FB_NOTE, note);
}

void CPPageFrosty::OnTimer(UINT_PTR nIDEvent)
{
    if (nIDEvent == 1) {
        UpdateNote();
    }
    __super::OnTimer(nIDEvent);
}
