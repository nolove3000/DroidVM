// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright DroidVM contributors
// Additional permissions apply; see ADDITIONAL-PERMISSIONS in the repository root.
package cn.classfun.droidvm.lib.data;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class XringO3Test {
    @Test
    public void recognizesTheReportedManufacturerAndModel() {
        assertTrue(XringO3.matches("XRing", "O3"));
        assertTrue(XringO3.matches(" xring ", " o3 "));
    }

    @Test
    public void rejectsOtherChipsAndIncompleteProperties() {
        assertFalse(XringO3.matches("XRing", "O1"));
        assertFalse(XringO3.matches("XRing", "O30"));
        assertFalse(XringO3.matches("Qualcomm", "O3"));
        assertFalse(XringO3.matches("XRing", ""));
        assertFalse(XringO3.matches(null, "O3"));
        assertFalse(XringO3.matches("XRing", null));
    }
}
