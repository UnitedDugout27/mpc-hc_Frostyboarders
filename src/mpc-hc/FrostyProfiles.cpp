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
#include "FrostyProfiles.h"

namespace
{
    struct Template {
        LPCTSTR name;
        LPCTSTR look;       // CFrostySettings::FromString, on top of the defaults
    };

    // Styles: 0 Frosty, 1 Clone, 2 Clone zoomed, 3 Gradient, 4 Plain.
    // Values follow the FrostyBorders script's own defaults for each option (at 1080 lines).
    const Template s_templates[] = {
        { _T("Frosty (default)"),
          _T("Style=0;Blur=100;Strip=25;Smoothing=50;Feather=0;Saturation=85;Grain=5;Divider=0;") },
        { _T("Frosty, heavy blur (Frosty2)"),
          _T("Style=0;Blur=250;Strip=25;Smoothing=50;Feather=0;Saturation=85;Grain=5;Divider=0;") },
        { _T("Frosty, feathered (Feather=24)"),
          _T("Style=0;Blur=100;Strip=25;Smoothing=50;Feather=55;Saturation=85;Grain=5;Divider=0;") },
        { _T("Frosty with divider (BDivider=2)"),
          _T("Style=0;Blur=100;Strip=25;Smoothing=50;Feather=0;Saturation=85;Grain=5;Divider=5;DividerColor=0;") },
        { _T("Clone borders (Clone=1)"),
          _T("Style=1;Blur=14;Smoothing=0;Feather=0;Saturation=85;Grain=3;Divider=0;") },
        { _T("Clone borders, zoomed (Clone=3)"),
          _T("Style=2;Blur=43;Smoothing=20;Feather=0;Saturation=85;Grain=3;Divider=0;") },
        { _T("Clone borders with divider (Clone=3, BDivider=2)"),
          _T("Style=2;Blur=43;Smoothing=20;Feather=0;Saturation=85;Grain=3;Divider=5;DividerColor=0;") },
        { _T("Colour gradient (FrostyGradient)"),
          _T("Style=3;BorderColor=32896;Smoothing=0;Feather=0;Saturation=100;Grain=5;Divider=0;") },
        { _T("Plain black (Plain)"),
          _T("Style=4;BorderColor=0;Smoothing=0;Feather=0;Saturation=100;Grain=0;Divider=0;") },
    };
    const CString s_templatePrefix = _T("Template: ");

    CAppSettings& App()
    {
        return AfxGetAppSettings();
    }
}

namespace FrostyProfiles
{
    int TemplateCount()
    {
        return _countof(s_templates);
    }

    int Count()
    {
        return TemplateCount() + (int)App().m_FrostyProfiles.size();
    }

    bool IsTemplate(int index)
    {
        return index >= 0 && index < TemplateCount();
    }

    CString Name(int index)
    {
        if (IsTemplate(index)) {
            return s_templates[index].name;
        }
        const int u = index - TemplateCount();
        if (u >= 0 && u < (int)App().m_FrostyProfiles.size()) {
            return App().m_FrostyProfiles[u].first;
        }
        return CString();
    }

    CString DisplayName(int index)
    {
        return IsTemplate(index) ? s_templatePrefix + Name(index) : Name(index);
    }

    int Find(const CString& name)
    {
        CString n = name;
        n.Trim();
        if (n.Find(s_templatePrefix) == 0) {
            n = n.Mid(s_templatePrefix.GetLength());
        }
        for (int i = 0; i < Count(); i++) {
            if (Name(i).CompareNoCase(n) == 0) {
                return i;
            }
        }
        return -1;
    }

    int ActiveIndex()
    {
        return App().strFrostyProfile.IsEmpty() ? -1 : Find(App().strFrostyProfile);
    }

    void Apply(int index)
    {
        auto& s = App().m_RenderersSettings.m_Frosty;
        if (IsTemplate(index)) {
            CRenderersSettings::CFrostySettings look;        // the defaults...
            look.FromString(s_templates[index].look);         // ...with the template's look
            s.CopyLook(look);
        } else {
            const int u = index - TemplateCount();
            if (u < 0 || u >= (int)App().m_FrostyProfiles.size()) {
                return;
            }
            s.FromString(App().m_FrostyProfiles[u].second);
        }
        App().strFrostyProfile = Name(index);
    }

    int SaveCurrent(const CString& name)
    {
        CString n = name;
        n.Trim();
        if (n.IsEmpty() || n.Find(s_templatePrefix) == 0) {
            return -1;
        }
        const int existing = Find(n);
        if (IsTemplate(existing)) {
            return -1;
        }
        auto& profiles = App().m_FrostyProfiles;
        const CString values = App().m_RenderersSettings.m_Frosty.ToString();
        int index;
        if (existing >= 0) {
            profiles[existing - TemplateCount()].second = values;
            index = existing;
        } else {
            profiles.emplace_back(n, values);
            index = Count() - 1;
        }
        App().strFrostyProfile = Name(index);
        return index;
    }

    bool Delete(int index)
    {
        if (IsTemplate(index)) {
            return false;
        }
        const int u = index - TemplateCount();
        auto& profiles = App().m_FrostyProfiles;
        if (u < 0 || u >= (int)profiles.size()) {
            return false;
        }
        if (App().strFrostyProfile.CompareNoCase(profiles[u].first) == 0) {
            App().strFrostyProfile.Empty();
        }
        profiles.erase(profiles.begin() + u);
        return true;
    }
}
