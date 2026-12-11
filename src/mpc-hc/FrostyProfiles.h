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

// FrostyBorders profiles: the built-in templates (looks from the FrostyBorders script's
// options) followed by the user's own saved profiles, as one list.
// A template changes only how the borders look; a saved profile restores every setting.
namespace FrostyProfiles
{
    int     Count();                    // templates + saved profiles
    int     TemplateCount();
    bool    IsTemplate(int index);
    CString Name(int index);            // as saved, or the template's name
    CString DisplayName(int index);     // "Template: ..." for templates
    int     Find(const CString& name);  // by Name(), case-insensitive; -1 if none
    int     ActiveIndex();              // the profile last loaded or saved; -1 if none

    // Applies a profile to the current settings and remembers it as the active one
    void    Apply(int index);

    // Saves the current settings under a name (replacing a saved profile of that name).
    // Returns its index, or -1 if the name is empty or a template's.
    int     SaveCurrent(const CString& name);

    // Deletes a saved profile (templates can't be deleted)
    bool    Delete(int index);
}
