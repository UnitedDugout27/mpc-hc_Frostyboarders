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

class CMainFrame;
class CMPCThemeMenu;

// View > FrostyBorders menu and the FrostyBorders hotkeys. Composed into CMainFrame,
// which routes their commands here from OnCmdMsg.
class CFrostyCommands : public CCmdTarget
{
    CMainFrame& m_frame;

public:
    explicit CFrostyCommands(CMainFrame& frame);

    afx_msg void OnToggle();
    afx_msg void OnUpdateToggle(CCmdUI* pCmdUI);
    afx_msg void OnBars();
    afx_msg void OnUpdateBars(CCmdUI* pCmdUI);
    afx_msg void OnSideCrop(UINT nID);
    afx_msg void OnUpdateSideCrop(CCmdUI* pCmdUI);
    afx_msg void OnTBCrop(UINT nID);
    afx_msg void OnUpdateTBCrop(CCmdUI* pCmdUI);
    afx_msg void OnSideNext();
    afx_msg void OnTBNext();
    afx_msg void OnFeatherNext();
    afx_msg void OnBlurNext();
    afx_msg void OnOptions();
    afx_msg void OnStyle(UINT nID);
    afx_msg void OnUpdateStyle(CCmdUI* pCmdUI);
    afx_msg void OnProfile(UINT nID);
    afx_msg void OnProfileNext();
    afx_msg void OnBarsScene();
    afx_msg void OnUpdateBarsScene(CCmdUI* pCmdUI);
    afx_msg void OnDownscale(UINT nID);
    afx_msg void OnUpdateDownscale(CCmdUI* pCmdUI);
    afx_msg void OnDownscaleNext();

    // Downscale sizes in menu order (0 = off) and their names
    static const int DownscaleSizes[5];
    static CString DownscaleName(int lines);
    // What Downscale does to the video playing: predicted for lines, or (lines < 0) what the
    // renderer reports for the last frame it drew
    static CString DownscaleReport(int lines, bool bShort = false);

    // Fills View > FrostyBorders > Profiles (templates, then saved profiles)
    void SetupProfilesSubMenu(CMPCThemeMenu& menu);

    DECLARE_MESSAGE_MAP()

private:
    void Changed(const CString& osd);
};
