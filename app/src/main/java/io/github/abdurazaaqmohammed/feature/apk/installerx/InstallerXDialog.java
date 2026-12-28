// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.mplite.installerx.InstallerXFacade;
import com.mplite.installerx.executor.BinderPackageInstaller;
import com.mplite.installerx.model.AuthorizerMode;
import com.mplite.installerx.model.ContainerType;
import com.mplite.installerx.model.InstallOptions;
import com.mplite.installerx.model.InstallPhase;
import com.mplite.installerx.model.InstallProgress;
import com.mplite.installerx.model.InstalledAppSnapshot;
import com.mplite.installerx.model.InstallerXException;
import com.mplite.installerx.model.PackageAnalysis;
import com.mplite.installerx.model.SignatureStatus;
import com.mplite.installerx.model.SplitEntry;
import com.mplite.installerx.model.VersionStatus;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.InstallerConfig;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.UiButtons;
import io.github.abdurazaaqmohammed.ui.common.views.ResponsiveButtonBar;
import io.github.abdurazaaqmohammed.ui.editor.FilePickerDialog;

/**
 * Native Material 3 Views installer dialog powered by {@code :installerx-core}.
 * Replaces the legacy install info + progress dialog pair with a single cohesive
 * flow: analysis -> preview/split/options -> live writing/commit -> launch/retry.
 */
public final class InstallerXDialog {

    @Nullable
    private static WeakReference<AlertDialog> sActiveDialog;
    @Nullable
    private static WeakReference<Activity> sActiveActivity;

    private InstallerXDialog() {
    }

    public static void show(@NonNull Activity activity, @NonNull List<File> files) {
        show(activity, files, null);
    }

    public static void show(@NonNull Activity activity,
                            @NonNull List<File> files,
                            @Nullable Runnable onDismiss) {
        if (activity.isFinishing() || activity.isDestroyed() || files.isEmpty()) {
            if (onDismiss != null) onDismiss.run();
            return;
        }
        AlertDialog existing = sActiveDialog != null ? sActiveDialog.get() : null;
        Activity existingOwner = sActiveActivity != null ? sActiveActivity.get() : null;
        if (existing != null && existing.isShowing()) {
            if (existingOwner == activity && !activity.isFinishing() && !activity.isDestroyed()) {
                return;
            }
            try {
                existing.dismiss();
            } catch (Throwable ignored) {
            }
            sActiveDialog = null;
            sActiveActivity = null;
        }

        MaterialAlertDialogBuilder builder = BaseDialog.builder(activity);
        Context ctx = builder.getContext();
        int pad = dp(ctx, 20);

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, dp(ctx, 12), pad, dp(ctx, 12));

        // Initial loading state
        LinearProgressIndicator loadingBar = new LinearProgressIndicator(ctx);
        loadingBar.setIndeterminate(true);
        TextView loadingText = new TextView(ctx);
        loadingText.setText(R.string.installerx_analyzing);
        loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltlp.topMargin = dp(ctx, 10);
        container.addView(loadingBar);
        container.addView(loadingText, ltlp);
        MPliteInstallerXBridge.applyFontTree(container);

        builder.setTitle(R.string.installerx_title)
                .setView(container)
                .setCancelable(true);

        AlertDialog dialog = builder.create();
        sActiveDialog = new WeakReference<>(dialog);
        sActiveActivity = new WeakReference<>(activity);
        final InstallerXFacade.CancellableHandle[] activeHandle = new InstallerXFacade.CancellableHandle[1];
        final boolean[] handedOff = {false};

        dialog.setOnDismissListener(d -> {
            if (sActiveDialog != null && sActiveDialog.get() == dialog) {
                sActiveDialog = null;
                sActiveActivity = null;
            }
            if (activeHandle[0] != null) activeHandle[0].cancel();
            if (!handedOff[0] && onDismiss != null) onDismiss.run();
        });
        try {
            dialog.show();
            DialogUtil.makeFullscreen(dialog);
            DialogUtil.applyAppFont(dialog);
        } catch (Throwable t) {
            if (sActiveDialog != null && sActiveDialog.get() == dialog) {
                sActiveDialog = null;
                sActiveActivity = null;
            }
            if (onDismiss != null) onDismiss.run();
            MpFeedback.show(activity, ctx.getString(R.string.installerx_analyze_failed,
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()), null);
            return;
        }

        activeHandle[0] = InstallerXFacade.analyze(activity, files, new InstallerXFacade.AnalysisCallback() {
            @Override
            public void onSuccess(@NonNull PackageAnalysis analysis) {
                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                if (analysis.getContainerType() == ContainerType.MODULE_ZIP && analysis.getModuleInfo() != null) {
                    handedOff[0] = true;
                    dialog.dismiss();
                    ModuleFlashDialog.show(activity, analysis.getModuleInfo(), onDismiss);
                    return;
                }
                bindAnalysisView(activity, ctx, dialog, container, analysis, activeHandle, handedOff, onDismiss);
            }

            @Override
            public void onError(@NonNull Throwable error) {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                dialog.dismiss();
                String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                MpFeedback.show(activity, ctx.getString(R.string.installerx_analyze_failed, msg), null);
            }
        });
    }

    private static void bindAnalysisView(@NonNull Activity activity,
                                         @NonNull Context ctx,
                                         @NonNull AlertDialog dialog,
                                         @NonNull LinearLayout rootContainer,
                                         @NonNull PackageAnalysis analysis,
                                         @NonNull InstallerXFacade.CancellableHandle[] activeHandle,
                                         @NonNull boolean[] handedOff,
                                         @Nullable Runnable onDismiss) {
        rootContainer.removeAllViews();

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);

        // 1. App Info Card: icon + label + package + version + sdk/size + signature
        LinearLayout infoCardBody = new LinearLayout(ctx);
        infoCardBody.setOrientation(LinearLayout.VERTICAL);
        infoCardBody.setPadding(dp(ctx, 16), dp(ctx, 16), dp(ctx, 16), dp(ctx, 14));

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iconView = new ImageView(ctx);
        int iconSize = dp(ctx, 52);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconSize, iconSize);
        ilp.setMarginEnd(dp(ctx, 14));
        if (analysis.getIcon() != null) {
            iconView.setImageDrawable(analysis.getIcon());
        } else {
            iconView.setImageResource(android.R.drawable.sym_def_app_icon);
        }
        iconView.setContentDescription(analysis.getAppLabel());
        header.addView(iconView, ilp);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView appNameView = new TextView(ctx);
        appNameView.setText(analysis.getAppLabel());
        appNameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        appNameView.setTypeface(Typeface.DEFAULT_BOLD);
        appNameView.setTextColor(colorOnSurface(ctx));
        appNameView.setMaxLines(2);
        appNameView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(appNameView);

        TextView pkgView = new TextView(ctx);
        pkgView.setText(analysis.getPackageName() + " · " + analysis.getContainerType().name());
        pkgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pkgView.setTextColor(colorOnSurfaceVariant(ctx));
        pkgView.setTextIsSelectable(true);
        addSpaced(titleCol, pkgView, dp(ctx, 2));

        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCardBody.addView(header);

        // Batch indicator if multi-APK
        if (!analysis.getExtraPackages().isEmpty()) {
            TextView batchView = new TextView(ctx);
            batchView.setText(ctx.getString(R.string.installerx_batch_summary, analysis.getExtraPackages().size() + 1));
            batchView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            batchView.setTypeface(Typeface.DEFAULT_BOLD);
            batchView.setTextColor(colorPrimary(ctx));
            addSpaced(infoCardBody, batchView, dp(ctx, 10));
        }

        // Auto-discovered split count notice
        if (analysis.getAutoDiscoveredSplitsCount() > 0) {
            TextView autoSplitsView = new TextView(ctx);
            autoSplitsView.setText(ctx.getString(
                    R.string.installerx_splits_auto_discovered,
                    analysis.getAutoDiscoveredSplitsCount()));
            autoSplitsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            autoSplitsView.setTypeface(Typeface.DEFAULT_BOLD);
            autoSplitsView.setTextColor(colorPrimary(ctx));
            addSpaced(infoCardBody, autoSplitsView, dp(ctx, 8));
        }

        // 2. Version & SDK status line
        TextView versionView = new TextView(ctx);
        versionView.setText(buildVersionLine(ctx, analysis));
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        if (analysis.getVersionStatus() == VersionStatus.DOWNGRADE) {
            versionView.setTextColor(colorError(ctx));
            versionView.setTypeface(Typeface.DEFAULT_BOLD);
        } else if (analysis.getVersionStatus() == VersionStatus.UPGRADE) {
            versionView.setTextColor(colorPrimary(ctx));
            versionView.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            versionView.setTextColor(colorOnSurface(ctx));
        }
        addSpaced(infoCardBody, versionView, dp(ctx, 12));

        TextView sdkSizeView = new TextView(ctx);
        String sdkLine = String.format(Locale.getDefault(), "minSdk %d · targetSdk %d · %s",
                analysis.getMinSdk(), analysis.getTargetSdk(),
                Formatter.formatShortFileSize(ctx, analysis.getSelectedSizeBytes()));
        sdkSizeView.setText(sdkLine);
        sdkSizeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sdkSizeView.setTextColor(colorOnSurfaceVariant(ctx));
        addSpaced(infoCardBody, sdkSizeView, dp(ctx, 4));

        // 3. Signature status (clickable to inspect full SHA-256)
        TextView sigView = new TextView(ctx);
        sigView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sigView.setMinHeight(dp(ctx, 48));
        sigView.setGravity(Gravity.CENTER_VERTICAL);
        TypedValue ripple = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            sigView.setBackgroundResource(ripple.resourceId);
        }
        switch (analysis.getSignatureStatus()) {
            case NEW_INSTALL:
                sigView.setText(R.string.installerx_sig_new);
                sigView.setTextColor(colorOnSurfaceVariant(ctx));
                break;
            case MATCH:
                sigView.setText(R.string.installerx_sig_match);
                sigView.setTextColor(colorPrimary(ctx));
                break;
            case MISMATCH:
                sigView.setText(R.string.installerx_sig_mismatch);
                sigView.setTextColor(colorError(ctx));
                sigView.setTypeface(Typeface.DEFAULT_BOLD);
                break;
            default:
                sigView.setText(R.string.installerx_sig_unknown);
                sigView.setTextColor(colorOnSurfaceVariant(ctx));
                break;
        }
        sigView.setOnClickListener(v -> showSignatureDetails(activity, analysis));
        addSpaced(infoCardBody, sigView, dp(ctx, 4));

        body.addView(wrapCard(ctx, infoCardBody, false));

        // 3b. Missing split warning & "Add split APKs" recovery card
        boolean showMissingSplitCard = analysis.isSplitRequired() && analysis.getSplits().isEmpty();
        LinearLayout missingSplitInner = new LinearLayout(ctx);
        missingSplitInner.setOrientation(LinearLayout.VERTICAL);
        missingSplitInner.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));

        TextView missingSplitText = new TextView(ctx);
        missingSplitText.setText(R.string.installerx_missing_split_warning);
        missingSplitText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        missingSplitText.setTextColor(colorError(ctx));
        missingSplitInner.addView(missingSplitText);

        MaterialButton addSplitsBtn = UiButtons.create(ctx, R.string.installerx_add_splits, UiButtons.Variant.OUTLINED);
        addSplitsBtn.setVisibility(showMissingSplitCard ? View.VISIBLE : View.GONE);
        addSpaced(missingSplitInner, addSplitsBtn, dp(ctx, 8));

        MaterialCardView missingSplitCard = wrapCard(ctx, missingSplitInner, true);
        missingSplitCard.setVisibility(showMissingSplitCard ? View.VISIBLE : View.GONE);
        addSpaced(body, missingSplitCard, dp(ctx, 12));

        addSplitsBtn.setOnClickListener(v -> launchAddSplitsPicker(
                activity, ctx, dialog, rootContainer, analysis, activeHandle, handedOff, onDismiss));

        // 4. Backend selector card (compact 2x2 Material 3 toggle grid)
        LinearLayout backendCardBody = new LinearLayout(ctx);
        backendCardBody.setOrientation(LinearLayout.VERTICAL);
        backendCardBody.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));

        TextView backendLabel = new TextView(ctx);
        backendLabel.setText(R.string.installerx_backend_label);
        backendLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        backendLabel.setTypeface(Typeface.DEFAULT_BOLD);
        backendLabel.setTextColor(colorPrimary(ctx));
        backendCardBody.addView(backendLabel);

        AuthorizerMode defaultMode = InstallerXPrefs.getAuthorizerMode(activity);
        final AuthorizerMode[] selectedMode = {defaultMode};
        final AuthorizerMode[] modes = {
                AuthorizerMode.AUTO,
                AuthorizerMode.ROOT,
                AuthorizerMode.SHIZUKU,
                AuthorizerMode.SYSTEM
        };
        final int[] modeLabels = {
                R.string.installerx_backend_auto,
                R.string.installerx_backend_root,
                R.string.installerx_backend_shizuku,
                R.string.installerx_backend_system
        };
        final MaterialButton[] backendButtons = new MaterialButton[4];

        LinearLayout backendGrid = new LinearLayout(ctx);
        backendGrid.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(ctx, 6);
        for (int row = 0; row < 2; row++) {
            LinearLayout rowLayout = new LinearLayout(ctx);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int idx = row * 2 + col;
                MaterialButton btn = makeBackendToggleButton(ctx, modeLabels[idx]);
                backendButtons[idx] = btn;
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col == 0) blp.setMarginEnd(gap);
                rowLayout.addView(btn, blp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (row > 0) rlp.topMargin = gap;
            backendGrid.addView(rowLayout, rlp);
        }

        final Runnable[] refreshBgHook = {null};
        Runnable refreshBackendSelection = () -> {
            for (int i = 0; i < modes.length; i++) {
                applyBackendButtonState(ctx, backendButtons[i], modes[i] == selectedMode[0]);
            }
            if (refreshBgHook[0] != null) refreshBgHook[0].run();
        };
        for (int i = 0; i < modes.length; i++) {
            final AuthorizerMode chosen = modes[i];
            backendButtons[i].setOnClickListener(v -> {
                if (selectedMode[0] == chosen) return;
                selectedMode[0] = chosen;
                refreshBackendSelection.run();
                InstallerXPrefs.setAuthorizerMode(activity, chosen);
            });
        }
        refreshBackendSelection.run();
        addSpaced(backendCardBody, backendGrid, dp(ctx, 8));
        addSpaced(body, wrapCard(ctx, backendCardBody, false), dp(ctx, 12));

        // 5. Split APK selector (expandable card)
        List<SplitEntry> splits = analysis.getSplits();
        final LinearLayout splitsBoxRef;
        if (!splits.isEmpty()) {
            LinearLayout splitsCardBody = new LinearLayout(ctx);
            splitsCardBody.setOrientation(LinearLayout.VERTICAL);
            splitsCardBody.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 8));

            MaterialButton splitsToggle = UiButtons.create(ctx, "▸ " + buildSplitsHeader(ctx, analysis), UiButtons.Variant.TEXT);
            splitsToggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout splitsBox = new LinearLayout(ctx);
            splitsBox.setOrientation(LinearLayout.VERTICAL);
            splitsBox.setVisibility(View.GONE);
            splitsBox.setPadding(dp(ctx, 6), 0, 0, dp(ctx, 4));
            splitsBoxRef = splitsBox;

            for (SplitEntry split : splits) {
                MaterialCheckBox cb = new MaterialCheckBox(ctx);
                String recTag = split.getRecommended()
                        ? " · " + ctx.getString(R.string.installerx_split_recommended) : "";
                cb.setText(split.getDisplayLabel() + " (" + Formatter.formatShortFileSize(ctx, split.getSizeBytes()) + recTag + ")");
                cb.setChecked(split.getSelected());
                cb.setOnCheckedChangeListener((btn, checked) -> {
                    split.setSelected(checked);
                    String prefix = splitsBox.getVisibility() == View.VISIBLE ? "▾ " : "▸ ";
                    splitsToggle.setText(prefix + buildSplitsHeader(ctx, analysis));
                    sdkSizeView.setText(String.format(Locale.getDefault(), "minSdk %d · targetSdk %d · %s",
                            analysis.getMinSdk(), analysis.getTargetSdk(),
                            Formatter.formatShortFileSize(ctx, analysis.getSelectedSizeBytes())));
                });
                splitsBox.addView(cb);
            }
            splitsToggle.setOnClickListener(v -> {
                boolean show = splitsBox.getVisibility() != View.VISIBLE;
                splitsBox.setVisibility(show ? View.VISIBLE : View.GONE);
                splitsToggle.setText((show ? "▾ " : "▸ ") + buildSplitsHeader(ctx, analysis));
            });
            splitsCardBody.addView(splitsToggle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            splitsCardBody.addView(splitsBox);
            addSpaced(body, wrapCard(ctx, splitsCardBody, false), dp(ctx, 12));
        } else {
            splitsBoxRef = null;
        }

        // 6. Install Options (expandable card, auto-expanded on downgrade / signature mismatch / testOnly)
        LinearLayout optsCardBody = new LinearLayout(ctx);
        optsCardBody.setOrientation(LinearLayout.VERTICAL);
        optsCardBody.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 8));

        boolean autoExpandOpts = analysis.getVersionStatus() == VersionStatus.DOWNGRADE
                || analysis.getSignatureStatus() == SignatureStatus.MISMATCH
                || analysis.isTestOnly();
        String optsHeaderLabel = ctx.getString(R.string.installerx_options_header);
        MaterialButton optsToggle = UiButtons.create(ctx,
                (autoExpandOpts ? "▾ " : "▸ ") + optsHeaderLabel, UiButtons.Variant.TEXT);
        optsToggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout optsBox = new LinearLayout(ctx);
        optsBox.setOrientation(LinearLayout.VERTICAL);
        optsBox.setVisibility(autoExpandOpts ? View.VISIBLE : View.GONE);
        optsBox.setPadding(dp(ctx, 6), 0, 0, dp(ctx, 4));

        // Global default preferences vs per-install overrides (downgrade, testOnly,
        // bypassLowTargetSdk, uninstallFirst): per-install overrides are initialized
        // from this package's analysis and never written back to InstallerXPrefs, so a
        // one-off signature mismatch or downgrade never pollutes subsequent installs.
        MaterialCheckBox cbSilentBg = makeCheck(ctx, R.string.installerx_opt_silent_bg,
                InstallerXPrefs.isSilentBackgroundInstall(activity));
        MaterialCheckBox cbDowngrade = makeCheck(ctx, R.string.installerx_opt_downgrade,
                analysis.getVersionStatus() == VersionStatus.DOWNGRADE);
        MaterialCheckBox cbTestOnly = makeCheck(ctx, R.string.installerx_opt_test_only,
                analysis.isTestOnly());
        MaterialCheckBox cbBypassSdk = makeCheck(ctx, R.string.installerx_opt_bypass_sdk,
                Build.VERSION.SDK_INT >= 34 && analysis.getTargetSdk() > 0 && analysis.getTargetSdk() < 23);
        MaterialCheckBox cbGrantPerms = makeCheck(ctx, R.string.installerx_opt_grant_perms,
                InstallerXPrefs.isGrantAllPermissions(activity));
        MaterialCheckBox cbDontKill = makeCheck(ctx, R.string.installerx_opt_dont_kill,
                InstallerXPrefs.isDontKillApp(activity));
        MaterialCheckBox cbAutoDelete = makeCheck(ctx, R.string.installerx_opt_auto_delete,
                InstallerXPrefs.isAutoDeleteSource(activity));
        MaterialCheckBox cbUninstallFirst = makeCheck(ctx, R.string.installerx_opt_uninstall_first,
                analysis.getSignatureStatus() == SignatureStatus.MISMATCH);
        MaterialCheckBox cbKeepData = makeCheck(ctx, R.string.installerx_opt_keep_data,
                InstallerXPrefs.isKeepDataOnUninstall(activity));
        cbKeepData.setEnabled(cbUninstallFirst.isChecked());

        cbSilentBg.setOnCheckedChangeListener((b, c) -> InstallerXPrefs.setSilentBackgroundInstall(activity, c));
        cbGrantPerms.setOnCheckedChangeListener((b, c) -> InstallerXPrefs.setGrantAllPermissions(activity, c));
        cbDontKill.setOnCheckedChangeListener((b, c) -> InstallerXPrefs.setDontKillApp(activity, c));
        cbAutoDelete.setOnCheckedChangeListener((b, c) -> InstallerXPrefs.setAutoDeleteSource(activity, c));
        cbUninstallFirst.setOnCheckedChangeListener((b, c) -> cbKeepData.setEnabled(c));
        cbKeepData.setOnCheckedChangeListener((b, c) -> InstallerXPrefs.setKeepDataOnUninstall(activity, c));

        optsBox.addView(cbSilentBg);
        optsBox.addView(cbDowngrade);
        optsBox.addView(cbTestOnly);
        optsBox.addView(cbBypassSdk);
        optsBox.addView(cbGrantPerms);
        optsBox.addView(cbDontKill);
        optsBox.addView(cbAutoDelete);
        if (analysis.getInstalled() != null) {
            optsBox.addView(cbUninstallFirst);
            optsBox.addView(cbKeepData);
        }

        String attribution = InstallerConfig.describeInstallerPackage(activity);
        if (!TextUtils.isEmpty(attribution)) {
            TextView attrView = new TextView(ctx);
            attrView.setText(ctx.getString(R.string.installerx_installer_attribution, attribution));
            attrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            attrView.setAlpha(0.72f);
            addSpaced(optsBox, attrView, dp(ctx, 4));
        }

        optsToggle.setOnClickListener(v -> {
            boolean show = optsBox.getVisibility() != View.VISIBLE;
            optsBox.setVisibility(show ? View.VISIBLE : View.GONE);
            optsToggle.setText((show ? "▾ " : "▸ ") + optsHeaderLabel);
        });
        optsCardBody.addView(optsToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        optsCardBody.addView(optsBox);
        addSpaced(body, wrapCard(ctx, optsCardBody, false), dp(ctx, 12));

        // Mixed module+APK option
        if (analysis.getContainerType() == ContainerType.MIXED_MODULE_APK && analysis.getModuleInfo() != null) {
            MaterialButton flashModBtn = UiButtons.create(ctx, R.string.installerx_mixed_flash_module, UiButtons.Variant.OUTLINED);
            flashModBtn.setOnClickListener(v -> {
                handedOff[0] = true;
                dialog.dismiss();
                ModuleFlashDialog.show(activity, analysis.getModuleInfo(), onDismiss);
            });
            addSpaced(body, flashModBtn, dp(ctx, 12));
        }

        // Scroll container with capped height so progress bar and action buttons stay always visible
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        rootContainer.addView(scroll, scrollLp);

        // 7. Pinned progress & result card (outside ScrollView so it is always visible during install)
        LinearLayout progressInner = new LinearLayout(ctx);
        progressInner.setOrientation(LinearLayout.VERTICAL);
        progressInner.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        LinearProgressIndicator progressBar = new LinearProgressIndicator(ctx);
        progressBar.setMax(100);
        TextView progressLabel = new TextView(ctx);
        progressLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        progressInner.addView(progressBar);
        addSpaced(progressInner, progressLabel, dp(ctx, 8));
        MaterialCardView progressBox = wrapCard(ctx, progressInner, true);
        progressBox.setVisibility(View.GONE);
        addSpaced(rootContainer, progressBox, dp(ctx, 10));

        // 8. Bottom action bar
        ResponsiveButtonBar actions = new ResponsiveButtonBar(ctx);
        actions.setAlignEnd(true);
        actions.setGapsDp(8, 8);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(ctx, 12);

        MaterialButton cancelBtn = UiButtons.create(ctx, R.string.cancel, UiButtons.Variant.TEXT);
        MaterialButton bgBtn = UiButtons.create(ctx, R.string.installerx_btn_background, UiButtons.Variant.TONAL);
        MaterialButton openBtn = UiButtons.create(ctx, R.string.installerx_launch_app, UiButtons.Variant.OUTLINED);
        openBtn.setVisibility(View.GONE);
        MaterialButton installBtn = UiButtons.create(ctx, R.string.install, UiButtons.Variant.PRIMARY);

        styleDialogActionButton(ctx, cancelBtn, true);
        styleDialogActionButton(ctx, bgBtn, false);
        styleDialogActionButton(ctx, openBtn, false);
        styleDialogActionButton(ctx, installBtn, false);

        actions.addView(cancelBtn);
        actions.addView(bgBtn);
        actions.addView(openBtn);
        actions.addView(installBtn);
        rootContainer.addView(actions, alp);

        MPliteInstallerXBridge.applyFontTree(rootContainer);

        cancelBtn.setOnClickListener(v -> {
            if (activeHandle[0] != null) activeHandle[0].cancel();
            dialog.dismiss();
        });

        openBtn.setOnClickListener(v -> {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(analysis.getPackageName());
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(launch);
            }
            dialog.dismiss();
        });

        final boolean[] installing = {false};

        final java.util.function.Supplier<InstallOptions> buildCurrentOptions = () ->
                MPliteInstallerXBridge.buildDefaultOptions(
                        activity,
                        selectedMode[0],
                        cbDowngrade.isChecked(),
                        cbTestOnly.isChecked(),
                        cbBypassSdk.isChecked(),
                        cbGrantPerms.isChecked(),
                        cbDontKill.isChecked(),
                        cbAutoDelete.isChecked(),
                        cbUninstallFirst.isChecked(),
                        cbKeepData.isChecked()
                );

        refreshBgHook[0] = () -> bgBtn.setAlpha(selectedMode[0] == AuthorizerMode.SYSTEM ? 0.55f : 1f);
        refreshBgHook[0].run();

        bgBtn.setOnClickListener(v -> {
            if (installing[0]) return;
            if (selectedMode[0] == AuthorizerMode.SYSTEM) {
                MpFeedback.show(activity, ctx.getString(R.string.installerx_silent_need_privilege), null);
                return;
            }
            installing[0] = true;
            InstallOptions options = buildCurrentOptions.get();
            handedOff[0] = true;
            dialog.dismiss();
            SilentBackgroundInstaller.startAnalyzed(activity, analysis, options, onDismiss);
        });

        installBtn.setOnClickListener(v -> {
            if (installing[0]) return;
            installing[0] = true;

            InstallOptions options = buildCurrentOptions.get();
            if (cbSilentBg.isChecked()) {
                handedOff[0] = true;
                dialog.dismiss();
                SilentBackgroundInstaller.startAnalyzed(activity, analysis, options, onDismiss);
                return;
            }

            installBtn.setEnabled(false);
            bgBtn.setVisibility(View.GONE);
            installBtn.setText(R.string.installerx_phase_preparing);
            setEnabledRecursive(backendGrid, false);
            setEnabledRecursive(optsBox, false);
            if (splitsBoxRef != null) setEnabledRecursive(splitsBoxRef, false);
            addSplitsBtn.setEnabled(false);
            progressBox.setVisibility(View.VISIBLE);
            progressBar.setIndeterminate(true);
            progressLabel.setTextColor(colorOnSurface(ctx));
            progressLabel.setText(R.string.installerx_phase_preparing);
            dialog.setCancelable(false);

            activeHandle[0] = InstallerXFacade.install(activity, analysis, options, new InstallerXFacade.InstallCallback() {
                @Override
                public void onProgress(@NonNull InstallProgress p) {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    String batchPrefix = "";
                    if (p.getPackageCount() > 1) {
                        batchPrefix = ctx.getString(
                                R.string.installerx_batch_item_progress,
                                p.getPackageIndex() + 1,
                                p.getPackageCount(),
                                p.getCurrentPackageName() != null ? p.getCurrentPackageName() : "") + " · ";
                    }
                    if (p.getPhase() == InstallPhase.WRITING && p.getTotalBytes() > 0) {
                        int pct = Math.max(0, Math.min(99, Math.round(p.getFraction() * 100f)));
                        progressBar.setIndeterminate(false);
                        progressBar.setProgress(pct);
                        installBtn.setText(pct + "%");
                        String name = p.getCurrentEntryName() != null ? p.getCurrentEntryName() : "";
                        progressLabel.setText(batchPrefix + ctx.getString(R.string.installerx_phase_writing,
                                name,
                                Formatter.formatShortFileSize(ctx, p.getBytesWritten()),
                                Formatter.formatShortFileSize(ctx, p.getTotalBytes()))
                                + " (" + pct + "%)");
                    } else if (p.getPhase() == InstallPhase.INSTALLING) {
                        progressBar.setIndeterminate(true);
                        installBtn.setText(R.string.installerx_phase_installing);
                        progressLabel.setText(batchPrefix + ctx.getString(R.string.installerx_phase_installing));
                    } else if (p.getPhase() == InstallPhase.PREPARING) {
                        progressBar.setIndeterminate(true);
                        installBtn.setText(R.string.installerx_phase_preparing);
                        progressLabel.setText(batchPrefix + ctx.getString(R.string.installerx_phase_preparing));
                    }
                }

                @Override
                public void onSuccess() {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    installing[0] = false;
                    dialog.setCancelable(true);
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(100);
                    progressLabel.setTextColor(colorPrimary(ctx));
                    String doneMsg = ctx.getString(R.string.installerx_silent_success, analysis.getAppLabel());
                    progressLabel.setText(doneMsg);
                    installBtn.setVisibility(View.GONE);
                    cancelBtn.setText(android.R.string.ok);
                    if (activity.getPackageManager().getLaunchIntentForPackage(analysis.getPackageName()) != null) {
                        openBtn.setVisibility(View.VISIBLE);
                    }
                    SilentBackgroundInstaller.showInstallResultToast(activity, doneMsg);
                }

                @Override
                public void onError(@NonNull Throwable error) {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    installing[0] = false;
                    dialog.setCancelable(true);
                    setEnabledRecursive(backendGrid, true);
                    setEnabledRecursive(optsBox, true);
                    if (splitsBoxRef != null) setEnabledRecursive(splitsBoxRef, true);
                    addSplitsBtn.setEnabled(true);
                    cbKeepData.setEnabled(cbUninstallFirst.isChecked());
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(0);
                    progressLabel.setTextColor(colorError(ctx));

                    String errorCode = error instanceof InstallerXException
                            ? ((InstallerXException) error).getErrorCode()
                            : null;
                    if (BinderPackageInstaller.ERROR_SYSTEM_CONFIRM_HIJACKED.equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_confirm_hijacked);
                    } else if ("INSTALL_FAILED_MISSING_SPLIT".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_missing_split);
                        missingSplitCard.setVisibility(View.VISIBLE);
                        addSplitsBtn.setVisibility(View.VISIBLE);
                    } else if ("INSTALL_FAILED_UPDATE_INCOMPATIBLE".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_signature_mismatch);
                        optsBox.setVisibility(View.VISIBLE);
                        optsToggle.setText("▾ " + optsHeaderLabel);
                        if (analysis.getInstalled() != null) {
                            cbUninstallFirst.setChecked(true);
                            cbUninstallFirst.setTextColor(colorError(ctx));
                            cbKeepData.setEnabled(true);
                        }
                    } else if ("INSTALL_FAILED_VERSION_DOWNGRADE".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_downgrade);
                        optsBox.setVisibility(View.VISIBLE);
                        optsToggle.setText("▾ " + optsHeaderLabel);
                        cbDowngrade.setChecked(true);
                    } else if ("INSTALL_FAILED_TEST_ONLY".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_test_only);
                        optsBox.setVisibility(View.VISIBLE);
                        optsToggle.setText("▾ " + optsHeaderLabel);
                        cbTestOnly.setChecked(true);
                    } else if ("INSTALL_FAILED_DEPRECATED_SDK_VERSION".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_low_sdk);
                        optsBox.setVisibility(View.VISIBLE);
                        optsToggle.setText("▾ " + optsHeaderLabel);
                        cbBypassSdk.setChecked(true);
                    } else if ("INSTALL_FAILED_NO_MATCHING_ABIS".equals(errorCode)) {
                        progressLabel.setText(R.string.installerx_error_no_matching_abis);
                    } else {
                        String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                        progressLabel.setText(ctx.getString(R.string.installerx_install_failed, msg));
                    }
                    installBtn.setEnabled(true);
                    installBtn.setText(R.string.installerx_retry);
                    bgBtn.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private static void launchAddSplitsPicker(@NonNull Activity activity,
                                              @NonNull Context ctx,
                                              @NonNull AlertDialog dialog,
                                              @NonNull LinearLayout rootContainer,
                                              @NonNull PackageAnalysis currentAnalysis,
                                              @NonNull InstallerXFacade.CancellableHandle[] activeHandle,
                                              @NonNull boolean[] handedOff,
                                              @Nullable Runnable onDismiss) {
        FilePickerDialog.Properties props = new FilePickerDialog.Properties();
        props.selection_mode = FilePickerDialog.MULTI_MODE;
        props.selection_type = FilePickerDialog.FILE_SELECT;
        props.extensions = new String[]{"apk"};
        props.restoreLastPath = false;

        File initialDir = null;
        if (!currentAnalysis.getSourceFiles().isEmpty()) {
            File primary = currentAnalysis.getSourceFiles().get(0);
            String originPath = MPliteInstallerXBridge.resolveOriginPath(primary);
            File parent = originPath != null ? new File(originPath).getParentFile() : primary.getParentFile();
            if (parent != null && parent.isDirectory() && parent.canRead()) {
                initialDir = parent;
            }
        }
        if (initialDir == null) {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloads != null && downloads.isDirectory()) {
                initialDir = downloads;
            }
        }
        props.offset = initialDir;

        FilePickerDialog picker = new FilePickerDialog(activity, props);
        picker.setTitle(ctx.getString(R.string.installerx_add_splits_picker_title));
        picker.setDialogSelectionListener(selectedPaths -> {
            if (selectedPaths == null || selectedPaths.length == 0) return;
            if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;

            Map<String, File> merged = new LinkedHashMap<>();
            for (File f : currentAnalysis.getSourceFiles()) {
                if (f != null && f.isFile()) {
                    merged.put(safeCanonicalPath(f), f);
                }
            }
            for (String path : selectedPaths) {
                if (TextUtils.isEmpty(path)) continue;
                File f = new File(path);
                if (f.isFile() && f.canRead()) {
                    merged.put(safeCanonicalPath(f), f);
                }
            }
            List<File> mergedList = new ArrayList<>(merged.values());
            if (mergedList.isEmpty()) return;

            rootContainer.removeAllViews();
            LinearProgressIndicator loadingBar = new LinearProgressIndicator(ctx);
            loadingBar.setIndeterminate(true);
            TextView loadingText = new TextView(ctx);
            loadingText.setText(R.string.installerx_analyzing);
            loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ltlp.topMargin = dp(ctx, 10);
            rootContainer.addView(loadingBar);
            rootContainer.addView(loadingText, ltlp);
            MPliteInstallerXBridge.applyFontTree(rootContainer);

            if (activeHandle[0] != null) activeHandle[0].cancel();
            activeHandle[0] = InstallerXFacade.analyze(activity, mergedList, new InstallerXFacade.AnalysisCallback() {
                @Override
                public void onSuccess(@NonNull PackageAnalysis updated) {
                    if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                    bindAnalysisView(activity, ctx, dialog, rootContainer, updated, activeHandle, handedOff, onDismiss);
                }

                @Override
                public void onError(@NonNull Throwable error) {
                    if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                    String msg = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                    MpFeedback.show(activity, ctx.getString(R.string.installerx_analyze_failed, msg), null);
                    bindAnalysisView(activity, ctx, dialog, rootContainer, currentAnalysis, activeHandle, handedOff, onDismiss);
                }
            });
        });
        picker.show();
    }

    @NonNull
    private static String safeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    private static String buildVersionLine(@NonNull Context ctx, @NonNull PackageAnalysis a) {
        String newVer = formatVersion(a.getVersionName(), a.getVersionCode());
        InstalledAppSnapshot inst = a.getInstalled();
        if (inst == null) {
            return ctx.getString(R.string.installerx_status_new) + " · " + newVer;
        }
        String oldVer = formatVersion(inst.getVersionName(), inst.getVersionCode());
        switch (a.getVersionStatus()) {
            case UPGRADE:
                return ctx.getString(R.string.installerx_status_upgrade, oldVer, newVer);
            case DOWNGRADE:
                return ctx.getString(R.string.installerx_status_downgrade, oldVer, newVer);
            case SAME:
                return ctx.getString(R.string.installerx_status_same, newVer);
            default:
                return newVer;
        }
    }

    private static String formatVersion(@Nullable String name, long code) {
        String n = TextUtils.isEmpty(name) ? "?" : name;
        return n + " (" + code + ")";
    }

    private static String buildSplitsHeader(@NonNull Context ctx, @NonNull PackageAnalysis analysis) {
        int selected = 0;
        for (SplitEntry e : analysis.getSplits()) {
            if (e.getSelected()) selected++;
        }
        return ctx.getString(R.string.installerx_splits_header,
                selected,
                analysis.getSplits().size(),
                Formatter.formatShortFileSize(ctx, analysis.getSelectedSizeBytes()));
    }

    private static void showSignatureDetails(@NonNull Activity activity, @NonNull PackageAnalysis analysis) {
        StringBuilder sb = new StringBuilder();
        sb.append("APK SHA-256:\n").append(analysis.getSignatureSha256() != null ? analysis.getSignatureSha256() : "-");
        if (analysis.getInstalled() != null) {
            sb.append("\n\nInstalled SHA-256:\n")
                    .append(analysis.getInstalled().getSignatureSha256() != null
                            ? analysis.getInstalled().getSignatureSha256() : "-");
        }
        BaseDialog.builder(activity)
                .setTitle(R.string.app_ops_info_signature)
                .setMessage(sb.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static MaterialButton makeBackendToggleButton(@NonNull Context ctx, int labelRes) {
        MaterialButton btn = UiButtons.create(ctx, labelRes, UiButtons.Variant.OUTLINED);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setInsetTop(0);
        btn.setInsetBottom(0);
        btn.setMinHeight(dp(ctx, 38));
        btn.setMinimumHeight(dp(ctx, 38));
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setPaddingRelative(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        btn.setCornerRadius(dp(ctx, 10));
        return btn;
    }

    private static void applyBackendButtonState(@NonNull Context ctx,
                                                @NonNull MaterialButton btn,
                                                boolean selected) {
        if (selected) {
            int bg = MaterialColors.getColor(ctx,
                    com.google.android.material.R.attr.colorSecondaryContainer, colorPrimary(ctx));
            int fg = MaterialColors.getColor(ctx,
                    com.google.android.material.R.attr.colorOnSecondaryContainer, colorOnSurface(ctx));
            btn.setBackgroundTintList(ColorStateList.valueOf(bg));
            btn.setTextColor(fg);
            btn.setStrokeWidth(0);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            int outline = MaterialColors.getColor(ctx,
                    com.google.android.material.R.attr.colorOutlineVariant, colorOnSurfaceVariant(ctx));
            btn.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
            btn.setTextColor(colorOnSurface(ctx));
            btn.setStrokeColor(ColorStateList.valueOf(outline));
            btn.setStrokeWidth(dp(ctx, 1));
            btn.setTypeface(Typeface.DEFAULT);
        }
    }

    private static MaterialCardView wrapCard(@NonNull Context ctx, @NonNull View child, boolean highSurface) {
        MaterialCardView card = new MaterialCardView(ctx);
        card.setCardElevation(0f);
        card.setRadius(ctx.getResources().getDimension(R.dimen.mp_radius_md));
        int bgAttr = highSurface
                ? com.google.android.material.R.attr.colorSurfaceContainerHigh
                : com.google.android.material.R.attr.colorSurfaceContainer;
        int fallbackBg = io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry.isDarkTheme(ctx)
                ? 0xFF1F1F1F : 0xFFF3F4F6;
        card.setCardBackgroundColor(MaterialColors.getColor(ctx, bgAttr, fallbackBg));
        int outline = MaterialColors.getColor(ctx,
                com.google.android.material.R.attr.colorOutlineVariant,
                colorOnSurfaceVariant(ctx));
        card.setStrokeColor(outline);
        card.setStrokeWidth(dp(ctx, 1));
        card.addView(child, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private static MaterialCheckBox makeCheck(@NonNull Context ctx, int textRes, boolean checked) {
        MaterialCheckBox cb = new MaterialCheckBox(ctx);
        cb.setText(textRes);
        cb.setChecked(checked);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return cb;
    }

    private static void addSpaced(@NonNull LinearLayout parent, @NonNull View child, int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        parent.addView(child, lp);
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

    private static void styleDialogActionButton(@NonNull Context ctx,
                                                @NonNull MaterialButton btn,
                                                boolean textVariant) {
        UiButtons.configureCompactPill(btn);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setSingleLine(true);
        if (textVariant) {
            btn.setPaddingRelative(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        }
    }

    private static int dp(@NonNull Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    private static int colorPrimary(@NonNull Context ctx) {
        return MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, 0xFF1976D2);
    }

    private static int colorError(@NonNull Context ctx) {
        return MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorError, 0xFFD32F2F);
    }

    private static int colorOnSurface(@NonNull Context ctx) {
        return MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFF222222);
    }

    private static int colorOnSurfaceVariant(@NonNull Context ctx) {
        return MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF666666);
    }
}
