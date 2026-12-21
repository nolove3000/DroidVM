// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright DroidVM contributors
// Additional permissions apply; see ADDITIONAL-PERMISSIONS in the repository root.
package cn.classfun.droidvm.ui.setup.step;

import static cn.classfun.droidvm.lib.utils.StringUtils.fmt;
import static cn.classfun.droidvm.lib.utils.ThreadUtils.runOnPool;
import static cn.classfun.droidvm.lib.utils.ThreadUtils.threadSleep;
import static cn.classfun.droidvm.ui.setup.SetupActivity.CHECK_DELAY;

import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import cn.classfun.droidvm.R;
import cn.classfun.droidvm.lib.data.GeniezoneSupports;
import cn.classfun.droidvm.lib.data.QcomChipName;
import cn.classfun.droidvm.lib.data.KvmSupports;
import cn.classfun.droidvm.lib.data.QcomGunyahSupports;
import cn.classfun.droidvm.lib.data.XringO3;
import cn.classfun.droidvm.ui.setup.SetupActivity;
import cn.classfun.droidvm.ui.setup.base.BaseCheckStepFragment;

public final class SocStepFragment extends BaseCheckStepFragment {
    private static final String TAG = "SocStepFragment";

    public SocStepFragment(SetupActivity activity) {
        this.activity = activity;
    }

    @Nullable
    @Override
    public View onCreateView(
        @NonNull LayoutInflater inflater,
        @Nullable ViewGroup container,
        @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_setup_step_soc, container, false);
    }

    @Override
    protected void runCheck() {
        showLoading(R.string.setup_soc_title, R.string.setup_soc_desc);
        runOnPool(this::operationThread);
    }

    private void operationThread() {
        threadSleep(CHECK_DELAY);
        var xringO3 = XringO3.isCurrent();
        var socModel = xringO3 ? "XRing O3" : QcomChipName.getCurrentSoC();
        Log.i(TAG, fmt("SoC model: %s", socModel));
        var supported = xringO3 || new QcomGunyahSupports(activity).isGunyahSupported(socModel)
            || new KvmSupports(activity).isKvmSupported(socModel)
            || new GeniezoneSupports(activity).isGeniezoneSupported(socModel);
        var detail = xringO3 ? activity.getString(R.string.setup_soc_xring_o3_detail)
            : activity.getString(R.string.setup_soc_detail,
                new QcomChipName(activity).lookupChipName(socModel));
        activity.runOnUiThread(() -> {
            if (!isAdded()) return;
            if (supported) {
                showSuccess(R.string.setup_soc_title, R.string.setup_soc_success);
                tvStepDesc.setText(getString(R.string.setup_soc_success, socModel));
            } else {
                showError(R.string.setup_soc_title, R.string.setup_soc_fail);
                tvStepDesc.setText(getString(R.string.setup_soc_fail, socModel));
            }
            showDetail(detail);
        });
    }
}
