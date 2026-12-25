// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.mplite.installerx.InstallerXFacade;
import com.mplite.installerx.model.ModuleInfo;
import com.mplite.installerx.model.RootMode;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Native Material 3 dialog for flashing Magisk / KernelSU / APatch module ZIPs
 * with live terminal output streaming.
 */
public final class ModuleFlashDialog {

    private ModuleFlashDialog() {
    }

    public static void show(@NonNull Activity activity, @NonNull ModuleInfo module) {
        show(activity, module, null);
    }

    public static void show(@NonNull Activity activity,
                            @NonNull ModuleInfo module,
                            @Nullable Runnable onDismiss) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            if (onDismiss != null) onDismiss.run();
            return;
        }

        MaterialAlertDialogBuilder builder = BaseDialog.builder(activity);
        Context ctx = builder.getContext();
        int pad = dp(ctx, 20);
        int gap = dp(ctx, 10);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(ctx, 12), pad, dp(ctx, 8));

        // Module header metadata
        TextView nameView = new TextView(ctx);
        nameView.setText(TextUtils.isEmpty(module.getName()) ? module.getId() : module.getName());
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(nameView);

        StringBuilder meta = new StringBuilder();
        if (!TextUtils.isEmpty(module.getId())) meta.append(module.getId());
        if (!TextUtils.isEmpty(module.getVersion())) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(module.getVersion());
        }
        if (!TextUtils.isEmpty(module.getAuthor())) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(module.getAuthor());
        }
        TextView metaView = new TextView(ctx);
        metaView.setText(meta.toString());
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        metaView.setAlpha(0.75f);
        root.addView(metaView);

        if (!TextUtils.isEmpty(module.getDescription())) {
            TextView descView = new TextView(ctx);
            descView.setText(module.getDescription());
            descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(ctx, 6);
            root.addView(descView, dlp);
        }

        // Root implementation selector
        RadioGroup modeGroup = new RadioGroup(ctx);
        modeGroup.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = gap;

        RadioButton rbAuto = makeRadio(ctx, ctx.getString(R.string.installerx_module_mode_auto));
        RadioButton rbKsu = makeRadio(ctx, "KSU");
        RadioButton rbApatch = makeRadio(ctx, "APatch");
        RadioButton rbMagisk = makeRadio(ctx, "Magisk");
        modeGroup.addView(rbAuto);
        modeGroup.addView(rbKsu);
        modeGroup.addView(rbApatch);
        modeGroup.addView(rbMagisk);
        rbAuto.setChecked(true);
        root.addView(modeGroup, mlp);

        // Progress bar
        LinearProgressIndicator progress = new LinearProgressIndicator(ctx);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = gap;
        root.addView(progress, plp);

        // Live terminal output
        ScrollView logScroll = new ScrollView(ctx);
        logScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 220));
        slp.topMargin = gap;
        TextView logText = new TextView(ctx);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logText.setTextIsSelectable(true);
        int bg = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant, 0xFF202020);
        logScroll.setBackgroundColor(bg);
        logScroll.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        logScroll.addView(logText);
        root.addView(logScroll, slp);

        // Action buttons row
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(ctx, 14);

        MaterialButton cancelBtn = UiButtons.create(ctx, R.string.cancel, UiButtons.Variant.TEXT);
        MaterialButton rebootBtn = UiButtons.create(ctx, R.string.installerx_module_reboot, UiButtons.Variant.OUTLINED);
        rebootBtn.setVisibility(View.GONE);
        MaterialButton flashBtn = UiButtons.create(ctx, R.string.installerx_module_flash, UiButtons.Variant.PRIMARY);

        LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(0, 1, 1f);
        View spacer = new View(ctx);
        actions.addView(cancelBtn);
        actions.addView(spacer, spacerLp);
        actions.addView(rebootBtn);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMarginStart(dp(ctx, 8));
        actions.addView(flashBtn, flp);
        root.addView(actions, alp);

        MPliteInstallerXBridge.applyFontTree(root);

        builder.setTitle(R.string.installerx_module_title)
                .setView(root)
                .setCancelable(true);

        AlertDialog dialog = builder.create();
        final InstallerXFacade.CancellableHandle[] handleRef = new InstallerXFacade.CancellableHandle[1];

        cancelBtn.setOnClickListener(v -> {
            if (handleRef[0] != null) handleRef[0].cancel();
            dialog.dismiss();
        });

        rebootBtn.setOnClickListener(v -> confirmReboot(activity));

        flashBtn.setOnClickListener(v -> {
            RootMode selectedMode = RootMode.AUTO;
            int checkedId = modeGroup.getCheckedRadioButtonId();
            if (checkedId == rbKsu.getId()) selectedMode = RootMode.KERNELSU;
            else if (checkedId == rbApatch.getId()) selectedMode = RootMode.APATCH;
            else if (checkedId == rbMagisk.getId()) selectedMode = RootMode.MAGISK;

            flashBtn.setEnabled(false);
            setEnabledRecursive(modeGroup, false);
            progress.setVisibility(View.VISIBLE);
            logScroll.setVisibility(View.VISIBLE);
            logText.setText(ctx.getString(R.string.installerx_module_flashing) + "\n");
            dialog.setCancelable(false);

            final boolean[] scrollPending = {false};
            final long[] lastScrollMs = {0L};
            final Runnable scrollTask = () -> {
                scrollPending[0] = false;
                lastScrollMs[0] = SystemClock.uptimeMillis();
                logScroll.fullScroll(View.FOCUS_DOWN);
            };
            final Runnable scheduleScroll = () -> {
                if (scrollPending[0]) return;
                scrollPending[0] = true;
                long elapsed = SystemClock.uptimeMillis() - lastScrollMs[0];
                long delay = elapsed >= 100L ? 0L : (100L - elapsed);
                logScroll.postDelayed(scrollTask, delay);
            };

            handleRef[0] = InstallerXFacade.flashModule(module, selectedMode, new InstallerXFacade.ModuleFlashCallback() {
                @Override
                public void onOutputLine(@NonNull String line) {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    logText.append(line + "\n");
                    scheduleScroll.run();
                }

                @Override
                public void onSuccess() {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    dialog.setCancelable(true);
                    setEnabledRecursive(modeGroup, true);
                    logText.append("\n" + ctx.getString(R.string.installerx_module_success) + "\n");
                    logScroll.removeCallbacks(scrollTask);
                    scrollPending[0] = false;
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                    cancelBtn.setText(android.R.string.ok);
                    flashBtn.setVisibility(View.GONE);
                    rebootBtn.setVisibility(View.VISIBLE);
                    MpFeedback.show(activity, ctx.getString(R.string.installerx_module_success), null);
                }

                @Override
                public void onError(@NonNull Throwable error) {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    dialog.setCancelable(true);
                    setEnabledRecursive(modeGroup, true);
                    String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                    logText.append("\n" + ctx.getString(R.string.installerx_module_failed, msg) + "\n");
                    logScroll.removeCallbacks(scrollTask);
                    scrollPending[0] = false;
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                    flashBtn.setEnabled(true);
                    flashBtn.setText(R.string.installerx_retry);
                    MpFeedback.show(activity, ctx.getString(R.string.installerx_module_failed, msg), null);
                }
            });
        });

        dialog.setOnDismissListener(d -> {
            if (handleRef[0] != null) handleRef[0].cancel();
            if (onDismiss != null) onDismiss.run();
        });
        dialog.show();
        DialogUtil.applyAppFont(dialog);
    }

    private static void confirmReboot(@NonNull Activity activity) {
        BaseDialog.builder(activity)
                .setTitle(R.string.installerx_module_reboot)
                .setMessage(R.string.installerx_module_reboot_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.installerx_module_reboot, (d, w) -> AppExecutors.io().execute(() -> {
                    try {
                        new ProcessBuilder("su", "-c", "reboot").start().waitFor();
                    } catch (Exception ignored) {
                    }
                }))
                .show();
    }

    private static void setEnabledRecursive(@NonNull View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                setEnabledRecursive(vg.getChildAt(i), enabled);
            }
        }
    }

    private static RadioButton makeRadio(@NonNull Context ctx, @NonNull String label) {
        RadioButton rb = new RadioButton(ctx);
        rb.setId(View.generateViewId());
        rb.setText(label);
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        rb.setMinHeight(dp(ctx, 48));
        return rb;
    }

    private static int dp(@NonNull Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }
}
