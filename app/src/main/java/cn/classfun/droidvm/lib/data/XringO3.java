// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright DroidVM contributors
// Additional permissions apply; see ADDITIONAL-PERMISSIONS in the repository root.
package cn.classfun.droidvm.lib.data;

import android.os.Build;

public final class XringO3 {
    private XringO3() {
    }

    /** Identifies the SoC from Android's build properties, without shell access. */
    public static boolean isCurrent() {
        return matches(Build.SOC_MANUFACTURER, Build.SOC_MODEL);
    }

    static boolean matches(String manufacturer, String model) {
        return manufacturer != null && model != null
            && "XRing".equalsIgnoreCase(manufacturer.trim())
            && "O3".equalsIgnoreCase(model.trim());
    }
}
