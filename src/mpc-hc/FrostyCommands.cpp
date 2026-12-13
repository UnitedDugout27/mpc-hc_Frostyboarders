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
#include "FrostyCommands.h"
#include "MainFrm.h"
#include "mplayerc.h"
#include "PPageFrosty.h"
#include "FrostyProfiles.h"

BEGIN_MESSAGE_MAP(CFrostyCommands, CCmdTarget)
    ON_COMMAND(ID_FROSTY_TOGGLE, OnToggle)
    ON_UPDATE_COMMAND_UI(ID_FROSTY_TOGGLE, OnUpdateToggle)
    ON_COMMAND(ID_FROSTY_BARS, OnBars)
    ON_UPDATE_COMMAND_UI(ID_FROSTY_BARS, OnUpdateBars)
    ON_COMMAND(ID_FROSTY_BARS_SCENE, OnBarsScene)
    ON_UPDATE_COMMAND_UI(ID_FROSTY_BARS_SCENE, OnUpdateBarsScene)
    ON_COMMAND_RANGE(ID_FROSTY_SIDE_0, ID_FROSTY_SIDE_6, OnSideCrop)
    ON_UPDATE_COMMAND_UI_RANGE(ID_FROSTY_SIDE_0, ID_FROSTY_SIDE_6, OnUpdateSideCrop)
    ON_COMMAND_RANGE(ID_FROSTY_TB_0, ID_FROSTY_TB_6, OnTBCrop)
    ON_UPDATE_COMMAND_UI_RANGE(ID_FROSTY_TB_0, ID_FROSTY_TB_6, OnUpdateTBCrop)
    ON_COMMAND(ID_FROSTY_SIDE_NEXT, OnSideNext)
    ON_COMMAND(ID_FROSTY_TB_NEXT, OnTBNext)
    ON_COMMAND(ID_FROSTY_FEATHER_NEXT, OnFeatherNext)
    ON_COMMAND(ID_FROSTY_BLUR_NEXT, OnBlurNext)
    ON_COMMAND(ID_FROSTY_OPTIONS, OnOptions)
    ON_COMMAND_RANGE(ID_FROSTY_STYLE_0, ID_FROSTY_STYLE_5, OnStyle)
    ON_UPDATE_COMMAND_UI_RANGE(ID_FROSTY_STYLE_0, ID_FROSTY_STYLE_5, OnUpdateStyle)
    ON_COMMAND_RANGE(ID_FROSTY_PROFILE_START, ID_FROSTY_PROFILE_END, OnProfile)
    ON_COMMAND(ID_FROSTY_PROFILE_NEXT, OnProfileNext)
    ON_COMMAND_RANGE(ID_FROSTY_DOWNSCALE_0, ID_FROSTY_DOWNSCALE_4, OnDownscale)
    ON_UPDATE_COMMAND_UI_RANGE(ID_FROSTY_DOWNSCALE_0, ID_FROSTY_DOWNSCALE_4, OnUpdateDownscale)
    ON_COMMAND(ID_FROSTY_DOWNSCALE_NEXT, OnDownscaleNext)
END_MESSAGE_MAP()

const int CFrostyCommands::DownscaleSizes[5] = { 0, 1080, 720, 540, 480 };

CString CFrostyCommands::DownscaleName(int lines)
{
    if (lines <= 0) {
        return _T("Off");
    }
    CString s;
    s.Format(_T("%dp"), lines);
    return s;
}

static CRenderersSettings::CFrostySettings& Frosty()
{
    return AfxGetAppSettings().m_RenderersSettings.m_Frosty;
}

// Next value up in steps; wraps to the first
static int NextStep(const int* steps, int count, int cur)
{
    for (int i = 0; i < count; i++) {
        if (steps[i] > cur) {
            return steps[i];
        }
    }
    return steps[0];
}

CFrostyCommands::CFrostyCommands(CMainFrame& frame)
    : m_frame(frame)
{
}

void CFrostyCommands::Changed(const CString& osd)
{
    CPPageFrosty::ApplyLive();
    m_frame.m_OSD.DisplayMessage(OSD_TOPLEFT, osd, 2000);
    AfxGetAppSettings().SaveSettings();
}

void CFrostyCommands::OnToggle()
{
    auto& s = Frosty();
    s.bEnabled = !s.bEnabled;
    Changed(s.bEnabled ? _T("FrostyBorders: On") : _T("FrostyBorders: Off"));
}

void CFrostyCommands::OnUpdateToggle(CCmdUI* pCmdUI)
{
    pCmdUI->SetCheck(Frosty().bEnabled);
}

void CFrostyCommands::OnBars()
{
    auto& s = Frosty();
    s.bBarsDetect = !s.bBarsDetect;
    Changed(s.bBarsDetect ? _T("Black bars detection: On") : _T("Black bars detection: Off"));
}

void CFrostyCommands::OnUpdateBars(CCmdUI* pCmdUI)
{
    pCmdUI->SetCheck(Frosty().bBarsDetect);
}

// Black bars: scene by scene (on) or one crop for the whole video (off). Turns detection on.
void CFrostyCommands::OnBarsScene()
{
    auto& s = Frosty();
    s.bBarsScene = !s.bBarsScene;
    s.bBarsDetect = true;
    Changed(s.bBarsScene ? _T("Black bars: scene by scene") : _T("Black bars: whole video"));
}

void CFrostyCommands::OnUpdateBarsScene(CCmdUI* pCmdUI)
{
    pCmdUI->SetCheck(Frosty().bBarsDetect && Frosty().bBarsScene);
}

void CFrostyCommands::OnSideCrop(UINT nID)
{
    auto& s = Frosty();
    s.iSideCrop = CPPageFrosty::CropPresets[nID - ID_FROSTY_SIDE_0];
    Changed(_T("Side borders crop: ") + CPPageFrosty::CropPresetName(s.iSideCrop));
}

void CFrostyCommands::OnUpdateSideCrop(CCmdUI* pCmdUI)
{
    pCmdUI->SetRadio(CPPageFrosty::CropPresetIndex(Frosty().iSideCrop) == (int)(pCmdUI->m_nID - ID_FROSTY_SIDE_0));
}

void CFrostyCommands::OnTBCrop(UINT nID)
{
    auto& s = Frosty();
    s.iTBCrop = CPPageFrosty::CropPresets[nID - ID_FROSTY_TB_0];
    Changed(_T("Top/bottom borders crop: ") + CPPageFrosty::CropPresetName(s.iTBCrop));
}

void CFrostyCommands::OnUpdateTBCrop(CCmdUI* pCmdUI)
{
    pCmdUI->SetRadio(CPPageFrosty::CropPresetIndex(Frosty().iTBCrop) == (int)(pCmdUI->m_nID - ID_FROSTY_TB_0));
}

void CFrostyCommands::OnSideNext()
{
    int i = (CPPageFrosty::CropPresetIndex(Frosty().iSideCrop) + 1) % _countof(CPPageFrosty::CropPresets);
    OnSideCrop(ID_FROSTY_SIDE_0 + i);
}

void CFrostyCommands::OnTBNext()
{
    int i = (CPPageFrosty::CropPresetIndex(Frosty().iTBCrop) + 1) % _countof(CPPageFrosty::CropPresets);
    OnTBCrop(ID_FROSTY_TB_0 + i);
}

void CFrostyCommands::OnFeatherNext()
{
    static const int steps[] = { 0, 25, 50, 100, 150, 200, 300, 400, 540 };
    auto& s = Frosty();
    s.iFeather = NextStep(steps, _countof(steps), s.iFeather);
    CString osd;
    osd.Format(_T("FrostyBorders feather: %d"), s.iFeather);
    Changed(osd);
}

void CFrostyCommands::OnBlurNext()
{
    static const int steps[] = { 50, 75, 100, 150, 200, 300 };
    auto& s = Frosty();
    s.iBlur = NextStep(steps, _countof(steps), s.iBlur);
    CString osd;
    osd.Format(_T("FrostyBorders blur: %d"), s.iBlur);
    Changed(osd);
}

void CFrostyCommands::OnOptions()
{
    m_frame.ShowOptions(IDD_PPAGEFROSTY);
}

void CFrostyCommands::OnStyle(UINT nID)
{
    static const LPCTSTR names[] = { _T("Frosty"), _T("Clone"), _T("Clone, zoomed"), _T("Colour gradient"), _T("Plain colour"),
                                     _T("Frosty2") };
    const int style = (int)(nID - ID_FROSTY_STYLE_0);
    Frosty().iStyle = style;
    Changed(CString(_T("FrostyBorders style: ")) + names[style]);
}

void CFrostyCommands::OnUpdateStyle(CCmdUI* pCmdUI)
{
    pCmdUI->SetRadio(Frosty().iStyle == (int)(pCmdUI->m_nID - ID_FROSTY_STYLE_0));
}

void CFrostyCommands::SetupProfilesSubMenu(CMPCThemeMenu& menu)
{
    while (menu.RemoveMenu(0, MF_BYPOSITION));
    const int active = FrostyProfiles::ActiveIndex();
    for (int i = 0; i < FrostyProfiles::Count() && ID_FROSTY_PROFILE_START + i <= ID_FROSTY_PROFILE_END; i++) {
        if (i == FrostyProfiles::TemplateCount()) {
            VERIFY(menu.AppendMenu(MF_SEPARATOR));      // templates above, saved profiles below
        }
        const UINT id = ID_FROSTY_PROFILE_START + i;
        VERIFY(menu.AppendMenu(MF_STRING | MF_ENABLED, id, SanitizeMenuLabel(FrostyProfiles::DisplayName(i))));
        if (i == active) {
            VERIFY(menu.CheckMenuRadioItem(id, id, id, MF_BYCOMMAND));
        }
    }
}

void CFrostyCommands::OnProfile(UINT nID)
{
    const int index = (int)(nID - ID_FROSTY_PROFILE_START);
    if (index < 0 || index >= FrostyProfiles::Count()) {
        return;
    }
    FrostyProfiles::Apply(index);
    Changed(_T("FrostyBorders profile: ") + FrostyProfiles::Name(index));
}

void CFrostyCommands::OnProfileNext()
{
    // Cycles through your saved profiles; with none saved, through the templates
    const int first = (FrostyProfiles::Count() > FrostyProfiles::TemplateCount()) ? FrostyProfiles::TemplateCount() : 0;
    const int count = FrostyProfiles::Count() - first;
    const int active = FrostyProfiles::ActiveIndex();
    const int next = (active >= first) ? first + (active - first + 1) % count : first;
    OnProfile(ID_FROSTY_PROFILE_START + next);
}

void CFrostyCommands::OnDownscale(UINT nID)
{
    const int i = (int)(nID - ID_FROSTY_DOWNSCALE_0);
    if (i < 0 || i >= _countof(DownscaleSizes)) {
        return;
    }
    Frosty().iDownscale = DownscaleSizes[i];
    Changed(_T("Downscale video: ") + DownscaleName(DownscaleSizes[i]) + _T(" - ") + DownscaleReport(DownscaleSizes[i]));
}

void CFrostyCommands::OnUpdateDownscale(CCmdUI* pCmdUI)
{
    const int i = (int)(pCmdUI->m_nID - ID_FROSTY_DOWNSCALE_0);
    pCmdUI->SetRadio(i >= 0 && i < _countof(DownscaleSizes) && Frosty().iDownscale == DownscaleSizes[i]);
}

void CFrostyCommands::OnDownscaleNext()
{
    int i = 0;
    for (int k = 0; k < _countof(DownscaleSizes); k++) {
        if (DownscaleSizes[k] == Frosty().iDownscale) {
            i = k;
        }
    }
    OnDownscale(ID_FROSTY_DOWNSCALE_0 + (i + 1) % _countof(DownscaleSizes));
}

CString CFrostyCommands::DownscaleReport(int lines, bool bShort)
{
    const bool actual = lines < 0;
    const CSize in(g_FrostyDownscale.inW, g_FrostyDownscale.inH);
    if (in.cx <= 0 || in.cy <= 0) {
        return bShort ? _T("no video playing") : _T("no video drawn yet");
    }
    if (actual) {
        lines = g_FrostyDownscale.lines;
    }
    const CSize out = actual ? CSize(g_FrostyDownscale.outW, g_FrostyDownscale.outH) : FrostyDownscaleSize(in, lines);
    CString s;
    if (bShort) {                       // the Options page's one line
        if (lines <= 0) {
            s.Format(_T("off, %dx%d at full size"), in.cx, in.cy);
        } else if (out == in && FrostyDownscaleSize(in, lines) == in) {
            s.Format(_T("%dx%d, already small: no change"), in.cx, in.cy);
        } else if (out == in) {
            s.Format(_T("%dx%d NOT downscaled (GPU refused)"), in.cx, in.cy);
        } else {
            s.Format(_T("%dx%d drawn at %dx%d"), in.cx, in.cy, out.cx, out.cy);
        }
        return s;
    }
    if (lines <= 0) {
        s.Format(_T("drawn at full size, %dx%d"), in.cx, in.cy);
    } else if (out == in && FrostyDownscaleSize(in, lines) == in) {
        s.Format(_T("this video is %dx%d, already %s or smaller: no change"), in.cx, in.cy, (LPCTSTR)DownscaleName(lines));
    } else if (out == in) {
        s.Format(_T("%dx%d NOT downscaled (the graphics card refused it)"), in.cx, in.cy);
    } else {
        s.Format(_T("%dx%d drawn at %dx%d"), in.cx, in.cy, out.cx, out.cy);
    }
    return s;
}
