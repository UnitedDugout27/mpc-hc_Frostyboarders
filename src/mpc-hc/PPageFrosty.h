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

#include "CMPCThemePPageBase.h"
#include "../filters/renderer/VideoRenderers/RenderersSettings.h"

// Options > FrostyBorders. Every change shows at once on the video behind the dialog;
// Cancel puts back the settings the page opened with.
class CPPageFrosty : public CMPCThemePPageBase
{
    DECLARE_DYNAMIC(CPPageFrosty)

public:
    CPPageFrosty();
    virtual ~CPPageFrosty() = default;

    enum { IDD = IDD_PPAGEFROSTY };

    // The crop presets, in menu and list order: Disabled, To screen, 75, 50, 45, 30, 25
    static const int CropPresets[7];
    static int CropPresetIndex(int value);
    static CString CropPresetName(int value);

    // Applies a FrostyBorders change made anywhere (page, menu, hotkey): redraws a paused video
    static void ApplyLive();

protected:
    virtual BOOL OnInitDialog();
    virtual BOOL OnApply();
    virtual void OnCancel();

    DECLARE_MESSAGE_MAP()

    afx_msg void OnControlChanged(UINT nID);
    afx_msg void OnReset();
    afx_msg void OnDividerChanged() { OnControlChanged(IDC_FB_DIVIDER); }
    afx_msg void OnStyleChanged() { OnControlChanged(IDC_FB_STYLE); }
    afx_msg void OnAutoToneChanged() { OnControlChanged(IDC_FB_AUTOTONE); }
    afx_msg void OnDownscaleChanged() { OnControlChanged(IDC_FB_DOWNSCALE); }
    afx_msg void OnBarsModeChanged() { OnControlChanged(IDC_FB_BARSMODE); }
    void EnableBarsControls(bool detect, bool scene);
    afx_msg void OnProfileSelected();
    afx_msg void OnProfileSave();
    afx_msg void OnProfileDelete();
    afx_msg void OnBorderColor();
    afx_msg void OnDividerColor();

private:
    CRenderersSettings::CFrostySettings m_original;    // as the page found them (for Cancel)
    bool m_bLoading = false;
    bool m_bReady = false;      // set once OnInitDialog has loaded the settings
    int m_borderColor = 0;      // 0xRRGGBB, shown on the colour buttons
    int m_dividerColor = 0;

    void ToControls(const CRenderersSettings::CFrostySettings& s);
    void FromControls(CRenderersSettings::CFrostySettings& s);
    void SetupSpin(UINT spinId, int lo, int hi);
    void UpdateNote();
    afx_msg void OnTimer(UINT_PTR nIDEvent);
    void EnableToneControls(bool enable);
    void FillProfiles();
    void ShowColors();
    bool PickColor(int& color);
};
