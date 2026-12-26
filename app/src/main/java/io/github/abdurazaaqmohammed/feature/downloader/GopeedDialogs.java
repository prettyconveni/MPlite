package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.editor.FilePickerDialog;

/**
 * Full-featured Material 3 dialogs for the integrated Gopeed downloader:
 * <ul>
 *     <li>Create download dialog (Single URL / Torrent / Batch URLs + directory &amp; torrent picker + multi-file selector)</li>
 *     <li>Live task detail dialog (speed, ETA, BT peers/seeders/pieces stats, sub-files list, quick actions)</li>
 *     <li>Full Gopeed settings dialog (General, Proxy, BitTorrent, Local HTTP API server)</li>
 * </ul>
 */
final class GopeedDialogs {

    interface Host {
        @NonNull
        Context getContext();

        boolean isUiDead();

        boolean submitIo(@NonNull Runnable task);

        void showToast(@NonNull String msg);

        void onTaskCreated();

        void refreshTasks(boolean userTriggered);

        void runAction(@NonNull GopeedDownloaderActivity.ThrowingRunnable action, @Nullable String successMsg);

        void locateInFileManager(@NonNull String path);

        void openFileExternally(@NonNull File file);

        void shareFileExternally(@NonNull File file);

        void copyToClipboard(@NonNull String text);

        void showDeleteConfirmDialog(@NonNull GopeedModels.TaskItem item);

        @Nullable
        GopeedModels.TaskItem findLatestTask(@NonNull String taskId);
    }

    private GopeedDialogs() {}

    static void showDirectoryPicker(@NonNull Context context, @Nullable String initialDir,
                                    @NonNull java.util.function.Consumer<String> onSelected) {
        FilePickerDialog.Properties props = new FilePickerDialog.Properties();
        props.selection_mode = FilePickerDialog.SINGLE_MODE;
        props.selection_type = FilePickerDialog.DIR_SELECT;
        props.restoreLastPath = false;
        File start = !TextUtils.isEmpty(initialDir) ? new File(initialDir) : new File(GopeedPrefs.getDownloadDir(context));
        if (!start.exists()) start = start.getParentFile();
        if (start != null && start.exists()) {
            props.offset = start;
        }
        FilePickerDialog picker = new FilePickerDialog(context, props);
        picker.setTitle(context.getString(R.string.gopeed_pick_dir_title));
        picker.setDialogSelectionListener(files -> {
            if (files != null && files.length > 0 && !TextUtils.isEmpty(files[0])) {
                onSelected.accept(files[0]);
            }
        });
        picker.show();
    }

    static void showTorrentPicker(@NonNull Context context,
                                  @NonNull java.util.function.Consumer<String> onSelected) {
        FilePickerDialog.Properties props = new FilePickerDialog.Properties();
        props.selection_mode = FilePickerDialog.SINGLE_MODE;
        props.selection_type = FilePickerDialog.FILE_SELECT;
        props.extensions = new String[]{"torrent"};
        props.preferenceKey = "gopeed_torrent_picker";
        FilePickerDialog picker = new FilePickerDialog(context, props);
        picker.setTitle(context.getString(R.string.gopeed_pick_torrent_title));
        picker.setDialogSelectionListener(files -> {
            if (files != null && files.length > 0 && !TextUtils.isEmpty(files[0])) {
                onSelected.accept(files[0]);
            }
        });
        picker.show();
    }

    static void showCreateDownloadDialog(@NonNull Host host,
                                         @Nullable String initialUrl,
                                         @Nullable String initialFileName,
                                         @Nullable Map<String, String> initialHeaders,
                                         boolean autoResolve) {
        Context ctx = host.getContext();
        Handler mainHandler = new Handler(Looper.getMainLooper());
        int pad = dp(ctx, 16);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(ctx, 8), pad, dp(ctx, 16));
        scroll.addView(root);

        // Mode selector: Single / Batch
        ChipGroup modeGroup = new ChipGroup(ctx);
        modeGroup.setSingleSelection(true);
        modeGroup.setSelectionRequired(true);
        Chip singleChip = new Chip(ctx);
        singleChip.setId(View.generateViewId());
        singleChip.setText(R.string.gopeed_mode_single);
        singleChip.setCheckable(true);
        Chip batchChip = new Chip(ctx);
        batchChip.setId(View.generateViewId());
        batchChip.setText(R.string.gopeed_mode_batch);
        batchChip.setCheckable(true);
        modeGroup.addView(singleChip);
        modeGroup.addView(batchChip);
        modeGroup.check(singleChip.getId());
        root.addView(modeGroup);

        // URL input
        TextInputLayout urlLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_url));
        TextInputEditText urlInput = new TextInputEditText(urlLayout.getContext());
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        urlInput.setMaxLines(6);
        urlInput.setMinLines(2);
        if (!TextUtils.isEmpty(initialUrl)) urlInput.setText(initialUrl);
        urlLayout.addView(urlInput);
        root.addView(urlLayout);

        // Quick URL actions row: Resolve / Paste / Pick .torrent
        LinearLayout urlActions = new LinearLayout(ctx);
        urlActions.setOrientation(LinearLayout.HORIZONTAL);
        urlActions.setPadding(0, dp(ctx, 8), 0, dp(ctx, 4));

        MaterialButton resolveBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        resolveBtn.setText(R.string.gopeed_action_resolve);
        urlActions.addView(resolveBtn);

        MaterialButton pasteBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        pasteBtn.setText(R.string.gopeed_action_paste);
        LinearLayout.LayoutParams pasteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pasteLp.setMarginStart(dp(ctx, 8));
        urlActions.addView(pasteBtn, pasteLp);

        MaterialButton torrentBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        torrentBtn.setText(R.string.gopeed_action_open_torrent);
        LinearLayout.LayoutParams torLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        torLp.setMarginStart(dp(ctx, 8));
        urlActions.addView(torrentBtn, torLp);
        root.addView(urlActions);

        TextView resolveStatus = new TextView(ctx);
        resolveStatus.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));
        resolveStatus.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        resolveStatus.setVisibility(View.GONE);
        root.addView(resolveStatus);

        // File name (hidden in batch mode)
        TextInputLayout nameLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_filename));
        TextInputEditText nameInput = new TextInputEditText(nameLayout.getContext());
        if (!TextUtils.isEmpty(initialFileName)) nameInput.setText(initialFileName);
        nameLayout.addView(nameInput);
        root.addView(nameLayout);

        // Save directory + Browse button
        LinearLayout dirRow = new LinearLayout(ctx);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dirRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirRowLp.topMargin = dp(ctx, 8);
        dirRow.setLayoutParams(dirRowLp);

        TextInputLayout dirLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_save_dir));
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).topMargin = 0;
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).width = 0;
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).weight = 1f;
        TextInputEditText dirInput = new TextInputEditText(dirLayout.getContext());
        dirInput.setText(GopeedPrefs.getDownloadDir(ctx));
        dirLayout.addView(dirInput);
        dirRow.addView(dirLayout);

        MaterialButton browseDirBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        browseDirBtn.setText(R.string.gopeed_action_browse);
        LinearLayout.LayoutParams browseLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browseLp.setMarginStart(dp(ctx, 8));
        dirRow.addView(browseDirBtn, browseLp);
        root.addView(dirRow);

        browseDirBtn.setOnClickListener(v -> showDirectoryPicker(ctx, textOf(dirInput), dirInput::setText));

        // Connections preset chips
        TextView connLabel = new TextView(ctx);
        connLabel.setText(R.string.gopeed_label_connections);
        connLabel.setPadding(0, dp(ctx, 12), 0, dp(ctx, 4));
        connLabel.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
        root.addView(connLabel);

        ChipGroup connGroup = new ChipGroup(ctx);
        connGroup.setSingleSelection(true);
        connGroup.setSelectionRequired(true);
        int[] presets = {1, 8, 16, 32, 64, 128};
        int savedConn = GopeedPrefs.getConnections(ctx);
        int selectedChipId = View.NO_ID;
        for (int p : presets) {
            Chip chip = new Chip(ctx);
            chip.setId(View.generateViewId());
            chip.setText(String.valueOf(p));
            chip.setTag(p);
            chip.setCheckable(true);
            connGroup.addView(chip);
            if (p == savedConn) selectedChipId = chip.getId();
        }
        if (selectedChipId == View.NO_ID) {
            selectedChipId = connGroup.getChildAt(2).getId();
        }
        connGroup.check(selectedChipId);
        root.addView(connGroup);

        // Quick option: Auto extract archive
        MaterialCheckBox autoExtractCheck = new MaterialCheckBox(ctx);
        autoExtractCheck.setText(R.string.gopeed_opt_auto_extract);
        autoExtractCheck.setChecked(GopeedPrefs.isAutoExtract(ctx));
        root.addView(autoExtractCheck);

        // Advanced headers toggle
        boolean hasInitialAdvanced = initialHeaders != null && !initialHeaders.isEmpty();
        MaterialButton advancedToggle = new MaterialButton(
                ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dp(ctx, 6);
        advancedToggle.setLayoutParams(toggleLp);
        root.addView(advancedToggle);

        LinearLayout advancedContainer = new LinearLayout(ctx);
        advancedContainer.setOrientation(LinearLayout.VERTICAL);
        advancedContainer.setVisibility(hasInitialAdvanced ? View.VISIBLE : View.GONE);
        root.addView(advancedContainer);

        Runnable updateAdvancedLabel = () -> {
            boolean expanded = advancedContainer.getVisibility() == View.VISIBLE;
            advancedToggle.setText(expanded
                    ? "▲ " + ctx.getString(R.string.gopeed_hint_referer) + " / Cookie / UA"
                    : "▼ " + ctx.getString(R.string.gopeed_hint_referer) + " / Cookie / UA");
        };
        updateAdvancedLabel.run();
        advancedToggle.setOnClickListener(v -> {
            advancedContainer.setVisibility(
                    advancedContainer.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            updateAdvancedLabel.run();
        });

        TextInputLayout refLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_referer));
        TextInputEditText refInput = new TextInputEditText(refLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("Referer")) {
            refInput.setText(initialHeaders.get("Referer"));
        }
        refLayout.addView(refInput);
        advancedContainer.addView(refLayout);

        TextInputLayout cookieLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_cookie));
        TextInputEditText cookieInput = new TextInputEditText(cookieLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("Cookie")) {
            cookieInput.setText(initialHeaders.get("Cookie"));
        }
        cookieLayout.addView(cookieInput);
        advancedContainer.addView(cookieLayout);

        TextInputLayout uaLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_ua));
        TextInputEditText uaInput = new TextInputEditText(uaLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("User-Agent")) {
            uaInput.setText(initialHeaders.get("User-Agent"));
        }
        uaLayout.addView(uaInput);
        advancedContainer.addView(uaLayout);

        MaterialCheckBox skipCertCheck = new MaterialCheckBox(ctx);
        skipCertCheck.setText(R.string.gopeed_skip_verify_cert);
        advancedContainer.addView(skipCertCheck);

        // Multi-file selection container (with Select All / Invert + live total size)
        LinearLayout filesContainer = new LinearLayout(ctx);
        filesContainer.setOrientation(LinearLayout.VERTICAL);
        filesContainer.setPadding(0, dp(ctx, 10), 0, 0);
        root.addView(filesContainer);

        AtomicReference<String> resolvedIdRef = new AtomicReference<>(null);
        List<CheckBox> fileCheckBoxes = new ArrayList<>();
        List<GopeedModels.FileInfo> resolvedFiles = new ArrayList<>();

        modeGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            boolean isBatch = !checkedIds.isEmpty() && checkedIds.get(0) == batchChip.getId();
            urlLayout.setHint(ctx.getString(isBatch ? R.string.gopeed_hint_batch_urls : R.string.gopeed_hint_url));
            nameLayout.setVisibility(isBatch ? View.GONE : View.VISIBLE);
            resolveBtn.setVisibility(isBatch ? View.GONE : View.VISIBLE);
            torrentBtn.setVisibility(isBatch ? View.GONE : View.VISIBLE);
            filesContainer.setVisibility(isBatch ? View.GONE : View.VISIBLE);
            if (isBatch) {
                resolvedIdRef.set(null);
                resolveStatus.setVisibility(View.GONE);
            }
        });

        TextWatcher invalidateResolveWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                resolvedIdRef.set(null);
            }
        };
        urlInput.addTextChangedListener(invalidateResolveWatcher);
        refInput.addTextChangedListener(invalidateResolveWatcher);
        cookieInput.addTextChangedListener(invalidateResolveWatcher);
        uaInput.addTextChangedListener(invalidateResolveWatcher);
        skipCertCheck.setOnCheckedChangeListener((b, c) -> resolvedIdRef.set(null));

        Runnable doResolve = () -> {
            String rawUrl = textOf(urlInput);
            if (TextUtils.isEmpty(rawUrl)) {
                host.showToast(ctx.getString(R.string.gopeed_err_empty_url));
                return;
            }
            resolveBtn.setEnabled(false);
            resolveStatus.setVisibility(View.VISIBLE);
            resolveStatus.setText(R.string.gopeed_resolving);
            Map<String, String> headers = GopeedEngine.buildHeaders(
                    textOf(refInput), textOf(cookieInput), textOf(uaInput));
            boolean skipCert = skipCertCheck.isChecked();
            boolean submitted = host.submitIo(() -> {
                try {
                    GopeedModels.ResolveResult res = GopeedEngine.get().resolve(ctx, rawUrl, headers, skipCert);
                    mainHandler.post(() -> {
                        if (host.isUiDead()) return;
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(res.id);
                        filesContainer.removeAllViews();
                        fileCheckBoxes.clear();
                        resolvedFiles.clear();
                        if (res.res != null) {
                            String sizeText = res.res.size > 0
                                    ? Formatter.formatShortFileSize(ctx, res.res.size)
                                    : ctx.getString(R.string.gopeed_unknown_size);
                            String rangeTag = res.res.range
                                    ? ctx.getString(R.string.gopeed_range_supported)
                                    : ctx.getString(R.string.gopeed_range_unsupported);
                            resolveStatus.setText(sizeText + " · " + rangeTag);

                            if (TextUtils.isEmpty(textOf(nameInput))) {
                                if (!TextUtils.isEmpty(res.res.name)) {
                                    nameInput.setText(res.res.name);
                                } else if (res.res.files != null && !res.res.files.isEmpty()
                                        && res.res.files.get(0) != null) {
                                    nameInput.setText(res.res.files.get(0).name);
                                }
                            }
                            if (res.res.files != null && res.res.files.size() > 1) {
                                resolvedFiles.addAll(res.res.files);
                                TextView summaryTv = new TextView(ctx);
                                summaryTv.setTypeface(Typeface.DEFAULT_BOLD);
                                summaryTv.setTextColor(MaterialColors.getColor(
                                        ctx, com.google.android.material.R.attr.colorOnSurface, 0));
                                filesContainer.addView(summaryTv);

                                LinearLayout selBtns = new LinearLayout(ctx);
                                selBtns.setOrientation(LinearLayout.HORIZONTAL);
                                selBtns.setPadding(0, dp(ctx, 6), 0, dp(ctx, 4));
                                MaterialButton btnAll = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                                btnAll.setText(R.string.gopeed_action_select_all);
                                MaterialButton btnInvert = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                                btnInvert.setText(R.string.gopeed_action_invert_select);
                                LinearLayout.LayoutParams invLp = new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                                invLp.setMarginStart(dp(ctx, 8));
                                selBtns.addView(btnAll);
                                selBtns.addView(btnInvert, invLp);
                                filesContainer.addView(selBtns);

                                Runnable updateSummary = () -> {
                                    int count = 0;
                                    long totalBytes = 0L;
                                    for (int i = 0; i < fileCheckBoxes.size(); i++) {
                                        if (fileCheckBoxes.get(i).isChecked()) {
                                            count++;
                                            if (i < resolvedFiles.size() && resolvedFiles.get(i) != null) {
                                                totalBytes += Math.max(0L, resolvedFiles.get(i).size);
                                            }
                                        }
                                    }
                                    summaryTv.setText(ctx.getString(
                                            R.string.gopeed_selected_files_summary,
                                            count, resolvedFiles.size(),
                                            Formatter.formatShortFileSize(ctx, totalBytes)));
                                };

                                for (int i = 0; i < res.res.files.size(); i++) {
                                    GopeedModels.FileInfo f = res.res.files.get(i);
                                    if (f == null) continue;
                                    MaterialCheckBox cb = new MaterialCheckBox(ctx);
                                    cb.setChecked(true);
                                    cb.setTag(i);
                                    String sz = f.size > 0 ? " (" + Formatter.formatShortFileSize(ctx, f.size) + ")" : "";
                                    String prefix = !TextUtils.isEmpty(f.path) ? (f.path + "/") : "";
                                    cb.setText(prefix + f.name + sz);
                                    cb.setOnCheckedChangeListener((bv, checked) -> updateSummary.run());
                                    filesContainer.addView(cb);
                                    fileCheckBoxes.add(cb);
                                }
                                updateSummary.run();

                                btnAll.setOnClickListener(v -> {
                                    boolean allChecked = true;
                                    for (CheckBox cb : fileCheckBoxes) {
                                        if (!cb.isChecked()) {
                                            allChecked = false;
                                            break;
                                        }
                                    }
                                    for (CheckBox cb : fileCheckBoxes) {
                                        cb.setChecked(!allChecked);
                                    }
                                    updateSummary.run();
                                });
                                btnInvert.setOnClickListener(v -> {
                                    for (CheckBox cb : fileCheckBoxes) {
                                        cb.setChecked(!cb.isChecked());
                                    }
                                    updateSummary.run();
                                });
                            }
                        } else {
                            resolveStatus.setText(R.string.gopeed_resolve_ok);
                        }
                    });
                } catch (Throwable t) {
                    mainHandler.post(() -> {
                        if (host.isUiDead()) return;
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(null);
                        resolveStatus.setText(ctx.getString(R.string.gopeed_resolve_failed, safeMsg(t)));
                    });
                }
            });
            if (!submitted) {
                resolveBtn.setEnabled(true);
            }
        };

        resolveBtn.setOnClickListener(v -> doResolve.run());
        pasteBtn.setOnClickListener(v -> {
            String clip = MPliteDownloadReceiverActivity.readClipboardUrl(ctx);
            if (!TextUtils.isEmpty(clip)) {
                urlInput.setText(clip);
            } else {
                host.showToast(ctx.getString(R.string.gopeed_clipboard_no_url));
            }
        });
        torrentBtn.setOnClickListener(v -> showTorrentPicker(ctx, path -> {
            urlInput.setText(path);
            doResolve.run();
        }));

        AlertDialog dialog = BaseDialog.builder(ctx)
                .setTitle(R.string.gopeed_new_download)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.gopeed_action_start_download, null)
                .create();

        dialog.setOnShowListener(d -> {
            DialogUtil.keepButtonsHorizontal(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                boolean isBatch = modeGroup.getCheckedChipId() == batchChip.getId();
                String rawUrlText = textOf(urlInput);
                if (TextUtils.isEmpty(rawUrlText)) {
                    host.showToast(ctx.getString(R.string.gopeed_err_empty_url));
                    return;
                }
                String saveDir = textOf(dirInput);
                if (TextUtils.isEmpty(saveDir)) {
                    saveDir = GopeedPrefs.getDownloadDir(ctx);
                }
                int connections = GopeedPrefs.getConnections(ctx);
                View checkedChip = connGroup.findViewById(connGroup.getCheckedChipId());
                if (checkedChip != null && checkedChip.getTag() instanceof Integer) {
                    connections = (Integer) checkedChip.getTag();
                }
                Map<String, String> headers = GopeedEngine.buildHeaders(
                        textOf(refInput), textOf(cookieInput), textOf(uaInput));
                boolean skipCert = skipCertCheck.isChecked();
                boolean autoExtract = autoExtractCheck.isChecked();

                final String finalSaveDir = saveDir;
                final int finalConnections = connections;

                if (isBatch) {
                    List<String> urls = new ArrayList<>();
                    for (String line : rawUrlText.split("[\\r\\n]+")) {
                        String u = line.trim();
                        if (!u.isEmpty()) urls.add(u);
                    }
                    if (urls.isEmpty()) {
                        host.showToast(ctx.getString(R.string.gopeed_err_empty_url));
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    boolean submitted = host.submitIo(() -> {
                        try {
                            int count = GopeedEngine.get().createBatchTasks(
                                    ctx, urls, headers, finalSaveDir, finalConnections, skipCert, autoExtract);
                            mainHandler.post(() -> {
                                if (host.isUiDead()) return;
                                if (dialog.isShowing()) dialog.dismiss();
                                host.showToast(ctx.getString(R.string.gopeed_batch_started, count));
                                host.onTaskCreated();
                            });
                        } catch (Throwable t) {
                            mainHandler.post(() -> {
                                if (host.isUiDead()) return;
                                if (dialog.isShowing()) {
                                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                                }
                                host.showToast(ctx.getString(R.string.gopeed_create_failed, safeMsg(t)));
                            });
                        }
                    });
                    if (!submitted && dialog.isShowing()) {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    }
                    return;
                }

                String fileName = textOf(nameInput);
                List<Integer> selectedFiles = null;
                if (!fileCheckBoxes.isEmpty()) {
                    selectedFiles = new ArrayList<>();
                    for (CheckBox cb : fileCheckBoxes) {
                        if (cb.isChecked() && cb.getTag() instanceof Integer) {
                            selectedFiles.add((Integer) cb.getTag());
                        }
                    }
                    if (selectedFiles.isEmpty()) {
                        host.showToast(ctx.getString(R.string.gopeed_err_no_file_selected));
                        return;
                    }
                }
                String rid = resolvedIdRef.get();
                final List<Integer> finalSelected = selectedFiles;
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

                boolean submitted = host.submitIo(() -> {
                    try {
                        GopeedEngine.get().createTask(
                                ctx, rid, rawUrlText, headers, fileName,
                                finalSaveDir, finalConnections, finalSelected, skipCert, autoExtract);
                        mainHandler.post(() -> {
                            if (host.isUiDead()) return;
                            if (dialog.isShowing()) dialog.dismiss();
                            host.showToast(ctx.getString(R.string.gopeed_task_started));
                            host.onTaskCreated();
                        });
                    } catch (Throwable t) {
                        mainHandler.post(() -> {
                            if (host.isUiDead()) return;
                            if (dialog.isShowing()) {
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                            }
                            host.showToast(ctx.getString(R.string.gopeed_create_failed, safeMsg(t)));
                        });
                    }
                });
                if (!submitted && dialog.isShowing()) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                }
            });
            if (autoResolve && !TextUtils.isEmpty(initialUrl)) {
                doResolve.run();
            }
        });
        dialog.show();
    }

    static void showTaskDetailDialog(@NonNull Host host, @NonNull GopeedModels.TaskItem initialItem) {
        Context ctx = host.getContext();
        Handler mainHandler = new Handler(Looper.getMainLooper());
        int pad = dp(ctx, 16);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(ctx, 8), pad, dp(ctx, 16));
        scroll.addView(root);

        // Progress card
        MaterialCardView progCard = createSectionCard(ctx);
        LinearLayout progBox = new LinearLayout(ctx);
        progBox.setOrientation(LinearLayout.VERTICAL);
        progBox.setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14));
        progCard.addView(progBox);

        TextView statusHeader = new TextView(ctx);
        statusHeader.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        statusHeader.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, 0));
        progBox.addView(statusHeader);

        LinearProgressIndicator progressBar = new LinearProgressIndicator(ctx);
        progressBar.setTrackCornerRadius(dp(ctx, 4));
        progressBar.setTrackThickness(dp(ctx, 7));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = dp(ctx, 10);
        progBox.addView(progressBar, pbLp);

        TextView metricsText = new TextView(ctx);
        metricsText.setPadding(0, dp(ctx, 10), 0, 0);
        metricsText.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
        metricsText.setLineSpacing(dp(ctx, 3), 1f);
        progBox.addView(metricsText);

        TextView btStatsText = new TextView(ctx);
        btStatsText.setPadding(0, dp(ctx, 6), 0, 0);
        btStatsText.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        btStatsText.setLineSpacing(dp(ctx, 2), 1f);
        btStatsText.setVisibility(View.GONE);
        progBox.addView(btStatsText);

        root.addView(progCard);

        // Error card (visible only on error)
        MaterialCardView errCard = createSectionCard(ctx);
        errCard.setCardBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorErrorContainer, 0));
        TextView errText = new TextView(ctx);
        errText.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        errText.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnErrorContainer, 0));
        errCard.addView(errText);
        errCard.setVisibility(View.GONE);
        root.addView(errCard);

        // Info card: Protocol, Save path, URL, Created time
        MaterialCardView infoCard = createSectionCard(ctx);
        LinearLayout infoBox = new LinearLayout(ctx);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        infoCard.addView(infoBox);

        TextView infoPath = addDetailRow(ctx, infoBox, ctx.getString(R.string.gopeed_detail_path), "");
        TextView infoUrl = addDetailRow(ctx, infoBox, ctx.getString(R.string.gopeed_detail_url), "");
        TextView infoCreated = addDetailRow(ctx, infoBox, ctx.getString(R.string.gopeed_detail_created), "");
        root.addView(infoCard);

        // Multi-file list card
        MaterialCardView filesCard = createSectionCard(ctx);
        LinearLayout filesBox = new LinearLayout(ctx);
        filesBox.setOrientation(LinearLayout.VERTICAL);
        filesBox.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        filesCard.addView(filesBox);
        if (initialItem.meta != null && initialItem.meta.res != null
                && initialItem.meta.res.files != null && !initialItem.meta.res.files.isEmpty()) {
            TextView filesTitle = new TextView(ctx);
            filesTitle.setText(ctx.getString(R.string.gopeed_detail_files, initialItem.meta.res.files.size()));
            filesTitle.setTypeface(Typeface.DEFAULT_BOLD);
            filesTitle.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
            filesBox.addView(filesTitle);
            int limit = Math.min(initialItem.meta.res.files.size(), 50);
            for (int i = 0; i < limit; i++) {
                GopeedModels.FileInfo f = initialItem.meta.res.files.get(i);
                if (f == null) continue;
                TextView row = new TextView(ctx);
                row.setPadding(0, dp(ctx, 6), 0, 0);
                String sz = f.size > 0 ? " · " + Formatter.formatShortFileSize(ctx, f.size) : "";
                String prefix = !TextUtils.isEmpty(f.path) ? (f.path + "/") : "";
                row.setText("• " + prefix + f.name + sz);
                row.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
                filesBox.addView(row);
            }
            if (initialItem.meta.res.files.size() > limit) {
                TextView more = new TextView(ctx);
                more.setPadding(0, dp(ctx, 6), 0, 0);
                more.setText("… +" + (initialItem.meta.res.files.size() - limit));
                filesBox.addView(more);
            }
            root.addView(filesCard);
        }

        // Action buttons grid
        LinearLayout actionBox = new LinearLayout(ctx);
        actionBox.setOrientation(LinearLayout.VERTICAL);
        actionBox.setPadding(0, dp(ctx, 10), 0, 0);
        root.addView(actionBox);

        AtomicReference<GopeedModels.TaskItem> currentRef = new AtomicReference<>(initialItem);
        AtomicBoolean dialogAlive = new AtomicBoolean(true);

        MaterialButton btnToggle = new MaterialButton(ctx);
        LinearLayout.LayoutParams fullBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fullBtnLp.topMargin = dp(ctx, 6);
        actionBox.addView(btnToggle, fullBtnLp);

        LinearLayout secondaryRow1 = new LinearLayout(ctx);
        secondaryRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(ctx, 6);
        actionBox.addView(secondaryRow1, rowLp);

        MaterialButton btnOpenOrLocate = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams halfLp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        secondaryRow1.addView(btnOpenOrLocate, halfLp1);

        MaterialButton btnShareOrDir = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams halfLp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfLp2.setMarginStart(dp(ctx, 8));
        secondaryRow1.addView(btnShareOrDir, halfLp2);

        LinearLayout secondaryRow2 = new LinearLayout(ctx);
        secondaryRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionBox.addView(secondaryRow2, rowLp);

        MaterialButton btnCopyUrl = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnCopyUrl.setText(R.string.gopeed_action_copy_url);
        secondaryRow2.addView(btnCopyUrl, halfLp1);

        MaterialButton btnRedownload = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnRedownload.setText(R.string.gopeed_action_redownload);
        secondaryRow2.addView(btnRedownload, halfLp2);

        AlertDialog dialog = BaseDialog.builder(ctx)
                .setTitle(initialItem.getDisplayName())
                .setView(scroll)
                .setNegativeButton(R.string.gopeed_action_delete, (d, w) -> host.showDeleteConfirmDialog(currentRef.get()))
                .setPositiveButton(android.R.string.ok, null)
                .create();

        Runnable bindUi = () -> {
            GopeedModels.TaskItem item = currentRef.get();
            if (item == null) return;
            String proto = !TextUtils.isEmpty(item.protocol) ? item.protocol.toUpperCase(Locale.ROOT) : "HTTP";
            String stateStr;
            if (item.isDone()) stateStr = ctx.getString(R.string.gopeed_status_done);
            else if (item.isRunning()) stateStr = ctx.getString(R.string.gopeed_status_downloading);
            else if (item.isError()) stateStr = ctx.getString(R.string.gopeed_status_error);
            else if (item.isPaused()) stateStr = ctx.getString(R.string.gopeed_status_paused);
            else stateStr = ctx.getString(R.string.gopeed_status_waiting);

            int pct = item.getProgressPercent();
            statusHeader.setText(proto + " · " + stateStr + (pct >= 0 ? (" · " + pct + "%") : ""));

            if (pct >= 0) {
                progressBar.setIndeterminate(false);
                progressBar.setProgressCompat(pct, false);
            } else if (item.isRunning()) {
                progressBar.setIndeterminate(true);
            } else {
                progressBar.setIndeterminate(false);
                progressBar.setProgressCompat(0, false);
            }

            long total = item.getTotalSize();
            long dl = item.getDownloadedSize();
            long speed = item.getSpeed();
            long ulSpeed = item.getUploadSpeed();
            String dlStr = Formatter.formatShortFileSize(ctx, dl);
            String totalStr = total > 0 ? Formatter.formatShortFileSize(ctx, total) : ctx.getString(R.string.gopeed_unknown_size);
            StringBuilder mb = new StringBuilder();
            mb.append(ctx.getString(R.string.gopeed_detail_progress_line, dlStr, totalStr));
            if (item.isRunning()) {
                mb.append("\n").append(ctx.getString(R.string.gopeed_detail_speed_line,
                        Formatter.formatShortFileSize(ctx, speed) + "/s"));
                String eta = GopeedDownloaderActivity.formatEtaStatic(Math.max(0L, total - dl), speed);
                if (!TextUtils.isEmpty(eta)) {
                    mb.append(" · ").append(ctx.getString(R.string.gopeed_status_eta, eta));
                }
            }
            if (ulSpeed > 0L || item.getUploadedSize() > 0L) {
                mb.append("\n").append(ctx.getString(R.string.gopeed_detail_upload_line,
                        Formatter.formatShortFileSize(ctx, ulSpeed) + "/s",
                        Formatter.formatShortFileSize(ctx, item.getUploadedSize())));
            }
            metricsText.setText(mb.toString());

            String errMsg = item.getErrorMessage();
            if (item.isError() && !TextUtils.isEmpty(errMsg)) {
                errCard.setVisibility(View.VISIBLE);
                errText.setText(errMsg);
            } else {
                errCard.setVisibility(View.GONE);
            }

            String resolvedPath = item.getResolvedFilePath();
            String savePath = !TextUtils.isEmpty(resolvedPath) ? resolvedPath
                    : (!TextUtils.isEmpty(item.getSaveDir()) ? item.getSaveDir() : "-");
            infoPath.setText(savePath);
            infoPath.setOnClickListener(v -> {
                if (!"-".equals(savePath)) {
                    dialog.dismiss();
                    host.locateInFileManager(savePath);
                }
            });

            String url = item.getUrl();
            infoUrl.setText(!TextUtils.isEmpty(url) ? url : "-");
            infoUrl.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(url)) host.copyToClipboard(url);
            });
            infoCreated.setText(!TextUtils.isEmpty(item.createdAt) ? item.createdAt.replace('T', ' ').replace("Z", "") : "-");

            // Action buttons
            if (item.isDone()) {
                File f = !TextUtils.isEmpty(resolvedPath) ? new File(resolvedPath) : null;
                boolean isFile = f != null && f.isFile();
                if (isFile && GopeedDownloaderActivity.isApkLike(f.getName())) {
                    btnToggle.setText(R.string.gopeed_action_install_apk);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (ctx instanceof android.app.Activity act) {
                            MPliteInstallerXBridge.installFile(act, f);
                        } else {
                            host.openFileExternally(f);
                        }
                    });
                } else if (isFile) {
                    btnToggle.setText(R.string.gopeed_action_open_file);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        host.openFileExternally(f);
                    });
                } else {
                    btnToggle.setText(R.string.gopeed_action_locate);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (!"-".equals(savePath)) host.locateInFileManager(savePath);
                    });
                }
                btnOpenOrLocate.setText(R.string.gopeed_action_locate);
                btnOpenOrLocate.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (!"-".equals(savePath)) host.locateInFileManager(savePath);
                });
                btnShareOrDir.setText(R.string.gopeed_action_share);
                btnShareOrDir.setEnabled(isFile);
                btnShareOrDir.setOnClickListener(v -> {
                    if (isFile) {
                        dialog.dismiss();
                        host.shareFileExternally(f);
                    }
                });
            } else {
                if (item.isActive()) {
                    btnToggle.setText(R.string.gopeed_action_pause);
                    btnToggle.setOnClickListener(v -> host.runAction(() -> GopeedEngine.get().pauseTask(ctx, item.id), null));
                } else {
                    btnToggle.setText(R.string.gopeed_action_resume);
                    btnToggle.setOnClickListener(v -> host.runAction(() -> GopeedEngine.get().continueTask(ctx, item.id), null));
                }
                btnOpenOrLocate.setText(R.string.gopeed_action_locate_dir);
                btnOpenOrLocate.setOnClickListener(v -> {
                    String dir = item.getSaveDir();
                    if (!TextUtils.isEmpty(dir)) {
                        dialog.dismiss();
                        host.locateInFileManager(dir);
                    }
                });
                btnShareOrDir.setVisibility(View.GONE);
            }

            btnCopyUrl.setEnabled(!TextUtils.isEmpty(url));
            btnCopyUrl.setOnClickListener(v -> {
                if (!TextUtils.isEmpty(url)) host.copyToClipboard(url);
            });
            btnRedownload.setEnabled(!TextUtils.isEmpty(url));
            btnRedownload.setOnClickListener(v -> {
                dialog.dismiss();
                host.runAction(() -> GopeedEngine.get().redownloadTask(ctx, item),
                        ctx.getString(R.string.gopeed_task_started));
            });
        };

        Runnable statsPoller = new Runnable() {
            @Override
            public void run() {
                if (!dialogAlive.get() || host.isUiDead() || !dialog.isShowing()) return;
                GopeedModels.TaskItem latest = host.findLatestTask(initialItem.id);
                if (latest != null) {
                    currentRef.set(latest);
                    bindUi.run();
                }
                GopeedModels.TaskItem cur = currentRef.get();
                if (cur != null && (cur.isRunning() || cur.isBitTorrent())) {
                    host.submitIo(() -> {
                        GopeedModels.TaskStats stats = GopeedEngine.get().getTaskStats(ctx, cur.id);
                        if (stats != null && dialogAlive.get() && !host.isUiDead()) {
                            mainHandler.post(() -> {
                                if (!dialogAlive.get() || !dialog.isShowing()) return;
                                List<String> parts = new ArrayList<>();
                                if (stats.activePeers > 0 || stats.totalPeers > 0) {
                                    parts.add(ctx.getString(R.string.gopeed_stats_peers,
                                            stats.activePeers, stats.totalPeers,
                                            stats.connectedSeeders, stats.connectedLeechers));
                                }
                                if (stats.pieceCount > 0) {
                                    parts.add(ctx.getString(R.string.gopeed_stats_pieces,
                                            stats.completedPieces, stats.pieceCount));
                                }
                                if (stats.seedRatio > 0.001) {
                                    parts.add(String.format(Locale.US, "Ratio: %.2f", stats.seedRatio));
                                }
                                if (!parts.isEmpty()) {
                                    btStatsText.setVisibility(View.VISIBLE);
                                    btStatsText.setText(TextUtils.join("\n", parts));
                                }
                            });
                        }
                    });
                }
                mainHandler.postDelayed(this, 1000L);
            }
        };

        bindUi.run();
        dialog.setOnShowListener(d -> {
            DialogUtil.keepButtonsHorizontal(dialog);
            mainHandler.postDelayed(statsPoller, 400L);
        });
        dialog.setOnDismissListener(d -> {
            dialogAlive.set(false);
            mainHandler.removeCallbacks(statsPoller);
        });
        dialog.show();
    }

    static void showSettingsDialog(@NonNull Host host) {
        Context ctx = host.getContext();
        Handler mainHandler = new Handler(Looper.getMainLooper());
        int pad = dp(ctx, 16);

        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);

        TabLayout settingsTabs = new TabLayout(ctx);
        settingsTabs.setTabMode(TabLayout.MODE_SCROLLABLE);
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.gopeed_settings_tab_general));
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.gopeed_settings_tab_proxy));
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.gopeed_settings_tab_bt));
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.gopeed_settings_tab_advanced));
        outer.addView(settingsTabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout contentHost = new LinearLayout(ctx);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        contentHost.setPadding(pad, dp(ctx, 10), pad, dp(ctx, 16));
        scroll.addView(contentHost);
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // === TAB 0: GENERAL ===
        LinearLayout tabGeneral = new LinearLayout(ctx);
        tabGeneral.setOrientation(LinearLayout.VERTICAL);

        LinearLayout dirRow = new LinearLayout(ctx);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        TextInputLayout dirLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_dir));
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).topMargin = 0;
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).width = 0;
        ((LinearLayout.LayoutParams) dirLayout.getLayoutParams()).weight = 1f;
        TextInputEditText dirInput = new TextInputEditText(dirLayout.getContext());
        dirInput.setText(GopeedPrefs.getDownloadDir(ctx));
        dirLayout.addView(dirInput);
        dirRow.addView(dirLayout);
        MaterialButton pickDirBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        pickDirBtn.setText(R.string.gopeed_action_browse);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.setMarginStart(dp(ctx, 8));
        dirRow.addView(pickDirBtn, pLp);
        pickDirBtn.setOnClickListener(v -> showDirectoryPicker(ctx, textOf(dirInput), dirInput::setText));
        tabGeneral.addView(dirRow);

        TextInputLayout connLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_connections));
        TextInputEditText connInput = new TextInputEditText(connLayout.getContext());
        connInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        connInput.setText(String.valueOf(GopeedPrefs.getConnections(ctx)));
        connLayout.addView(connInput);
        tabGeneral.addView(connLayout);

        TextInputLayout maxRunLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_max_running));
        TextInputEditText maxRunInput = new TextInputEditText(maxRunLayout.getContext());
        maxRunInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        maxRunInput.setText(String.valueOf(GopeedPrefs.getMaxRunning(ctx)));
        maxRunLayout.addView(maxRunInput);
        tabGeneral.addView(maxRunLayout);

        TextInputLayout retriesLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_max_retries));
        TextInputEditText retriesInput = new TextInputEditText(retriesLayout.getContext());
        retriesInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        retriesInput.setText(String.valueOf(GopeedPrefs.getMaxRetries(ctx)));
        retriesLayout.addView(retriesInput);
        tabGeneral.addView(retriesLayout);

        TextInputLayout uaLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_ua));
        TextInputEditText uaInput = new TextInputEditText(uaLayout.getContext());
        uaInput.setText(GopeedPrefs.getUserAgent(ctx));
        uaLayout.addView(uaInput);
        tabGeneral.addView(uaLayout);

        MaterialSwitch swAutoStart = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_auto_start), GopeedPrefs.isAutoStartTasks(ctx));
        MaterialSwitch swAutoCategorize = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_auto_categorize), GopeedPrefs.isAutoCategorize(ctx));
        MaterialSwitch swAutoExtract = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_opt_auto_extract), GopeedPrefs.isAutoExtract(ctx));
        MaterialSwitch swDeleteExtract = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_delete_after_extract), GopeedPrefs.isDeleteAfterExtract(ctx));

        // === TAB 1: PROXY ===
        LinearLayout tabProxy = new LinearLayout(ctx);
        tabProxy.setOrientation(LinearLayout.VERTICAL);
        tabProxy.setVisibility(View.GONE);

        MaterialSwitch swProxyEnable = addSwitchRow(ctx, tabProxy,
                ctx.getString(R.string.gopeed_settings_proxy_enable), GopeedPrefs.isProxyEnabled(ctx));

        TextView schemeLabel = new TextView(ctx);
        schemeLabel.setText(R.string.gopeed_settings_proxy_scheme);
        schemeLabel.setPadding(0, dp(ctx, 10), 0, dp(ctx, 4));
        tabProxy.addView(schemeLabel);

        ChipGroup schemeGroup = new ChipGroup(ctx);
        schemeGroup.setSingleSelection(true);
        schemeGroup.setSelectionRequired(true);
        String[] schemes = {"http", "https", "socks5"};
        String savedScheme = GopeedPrefs.getProxyScheme(ctx);
        int checkedSchemeId = View.NO_ID;
        for (String sc : schemes) {
            Chip c = new Chip(ctx);
            c.setId(View.generateViewId());
            c.setText(sc.toUpperCase(Locale.ROOT));
            c.setTag(sc);
            c.setCheckable(true);
            schemeGroup.addView(c);
            if (sc.equalsIgnoreCase(savedScheme)) checkedSchemeId = c.getId();
        }
        if (checkedSchemeId == View.NO_ID) checkedSchemeId = schemeGroup.getChildAt(0).getId();
        schemeGroup.check(checkedSchemeId);
        tabProxy.addView(schemeGroup);

        TextInputLayout proxyHostLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_proxy_host));
        TextInputEditText proxyHostInput = new TextInputEditText(proxyHostLayout.getContext());
        proxyHostInput.setText(GopeedPrefs.getProxyHost(ctx));
        proxyHostLayout.addView(proxyHostInput);
        tabProxy.addView(proxyHostLayout);

        TextInputLayout proxyUsrLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_proxy_usr));
        TextInputEditText proxyUsrInput = new TextInputEditText(proxyUsrLayout.getContext());
        proxyUsrInput.setText(GopeedPrefs.getProxyUsr(ctx));
        proxyUsrLayout.addView(proxyUsrInput);
        tabProxy.addView(proxyUsrLayout);

        TextInputLayout proxyPwdLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_proxy_pwd));
        TextInputEditText proxyPwdInput = new TextInputEditText(proxyPwdLayout.getContext());
        proxyPwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        proxyPwdInput.setText(GopeedPrefs.getProxyPwd(ctx));
        proxyPwdLayout.addView(proxyPwdInput);
        tabProxy.addView(proxyPwdLayout);

        // === TAB 2: BITTORRENT ===
        LinearLayout tabBt = new LinearLayout(ctx);
        tabBt.setOrientation(LinearLayout.VERTICAL);
        tabBt.setVisibility(View.GONE);

        TextInputLayout btPortLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_bt_port));
        TextInputEditText btPortInput = new TextInputEditText(btPortLayout.getContext());
        btPortInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        btPortInput.setText(String.valueOf(GopeedPrefs.getBtListenPort(ctx)));
        btPortLayout.addView(btPortInput);
        tabBt.addView(btPortLayout);

        MaterialSwitch swAutoTorrent = addSwitchRow(ctx, tabBt,
                ctx.getString(R.string.gopeed_settings_bt_auto_torrent), GopeedPrefs.isBtAutoTorrent(ctx));
        MaterialSwitch swDelTorrent = addSwitchRow(ctx, tabBt,
                ctx.getString(R.string.gopeed_settings_bt_delete_torrent), GopeedPrefs.isBtDeleteTorrentAfterDownload(ctx));
        MaterialSwitch swSeedKeep = addSwitchRow(ctx, tabBt,
                ctx.getString(R.string.gopeed_settings_bt_seed_keep), GopeedPrefs.isBtSeedKeep(ctx));

        TextInputLayout seedRatioLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_bt_seed_ratio));
        TextInputEditText seedRatioInput = new TextInputEditText(seedRatioLayout.getContext());
        seedRatioInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        seedRatioInput.setText(String.valueOf(GopeedPrefs.getBtSeedRatio(ctx)));
        seedRatioLayout.addView(seedRatioInput);
        tabBt.addView(seedRatioLayout);

        TextInputLayout seedTimeLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_bt_seed_time));
        TextInputEditText seedTimeInput = new TextInputEditText(seedTimeLayout.getContext());
        seedTimeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        seedTimeInput.setText(String.valueOf(GopeedPrefs.getBtSeedTime(ctx)));
        seedTimeLayout.addView(seedTimeInput);
        tabBt.addView(seedTimeLayout);

        TextInputLayout trackersLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_bt_trackers));
        TextInputEditText trackersInput = new TextInputEditText(trackersLayout.getContext());
        trackersInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        trackersInput.setMinLines(4);
        trackersInput.setMaxLines(8);
        trackersInput.setText(GopeedPrefs.getBtTrackersRaw(ctx));
        trackersLayout.addView(trackersInput);
        tabBt.addView(trackersLayout);

        MaterialButton fillTrackersBtn = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        fillTrackersBtn.setText(R.string.gopeed_settings_bt_fill_trackers);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = dp(ctx, 8);
        tabBt.addView(fillTrackersBtn, ftLp);
        fillTrackersBtn.setOnClickListener(v -> {
            trackersInput.setText(GopeedPrefs.BUILTIN_PUBLIC_TRACKERS);
            host.showToast(ctx.getString(R.string.gopeed_settings_bt_trackers_filled));
        });

        // === TAB 3: ADVANCED / LOCAL HTTP API ===
        LinearLayout tabAdv = new LinearLayout(ctx);
        tabAdv.setOrientation(LinearLayout.VERTICAL);
        tabAdv.setVisibility(View.GONE);

        TextView apiDesc = new TextView(ctx);
        apiDesc.setText(R.string.gopeed_settings_api_desc);
        apiDesc.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        tabAdv.addView(apiDesc);

        TextView apiStateTv = new TextView(ctx);
        apiStateTv.setPadding(0, dp(ctx, 10), 0, dp(ctx, 10));
        apiStateTv.setTypeface(Typeface.MONOSPACE);
        apiStateTv.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
        apiStateTv.setText("...");
        tabAdv.addView(apiStateTv);

        LinearLayout apiBtnRow = new LinearLayout(ctx);
        apiBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        MaterialButton btnStartApi = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnStartApi.setText(R.string.gopeed_settings_api_start);
        MaterialButton btnStopApi = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnStopApi.setText(R.string.gopeed_settings_api_stop);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.setMarginStart(dp(ctx, 8));
        apiBtnRow.addView(btnStartApi);
        apiBtnRow.addView(btnStopApi, spLp);
        tabAdv.addView(apiBtnRow);

        Runnable refreshApiState = () -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().getApiServerState(ctx);
                mainHandler.post(() -> {
                    if (!host.isUiDead()) apiStateTv.setText(TextUtils.isEmpty(st) ? "-" : st);
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (!host.isUiDead()) apiStateTv.setText(safeMsg(t));
                });
            }
        });
        btnStartApi.setOnClickListener(v -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().startApiServer(ctx);
                mainHandler.post(() -> {
                    if (!host.isUiDead()) apiStateTv.setText(st);
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (!host.isUiDead()) host.showToast(safeMsg(t));
                });
            }
        }));
        btnStopApi.setOnClickListener(v -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().stopApiServer(ctx);
                mainHandler.post(() -> {
                    if (!host.isUiDead()) apiStateTv.setText(st);
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (!host.isUiDead()) host.showToast(safeMsg(t));
                });
            }
        }));

        contentHost.addView(tabGeneral);
        contentHost.addView(tabProxy);
        contentHost.addView(tabBt);
        contentHost.addView(tabAdv);

        settingsTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int pos = tab.getPosition();
                tabGeneral.setVisibility(pos == 0 ? View.VISIBLE : View.GONE);
                tabProxy.setVisibility(pos == 1 ? View.VISIBLE : View.GONE);
                tabBt.setVisibility(pos == 2 ? View.VISIBLE : View.GONE);
                tabAdv.setVisibility(pos == 3 ? View.VISIBLE : View.GONE);
                if (pos == 3) refreshApiState.run();
            }
            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}
            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });

        AlertDialog dialog = BaseDialog.builder(ctx)
                .setTitle(R.string.gopeed_settings_title)
                .setView(outer)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    // Save General
                    GopeedPrefs.setDownloadDir(ctx, textOf(dirInput));
                    GopeedPrefs.setConnections(ctx, parseIntSafe(textOf(connInput), GopeedPrefs.DEFAULT_CONNECTIONS));
                    GopeedPrefs.setMaxRunning(ctx, parseIntSafe(textOf(maxRunInput), GopeedPrefs.DEFAULT_MAX_RUNNING));
                    GopeedPrefs.setMaxRetries(ctx, parseIntSafe(textOf(retriesInput), GopeedPrefs.DEFAULT_MAX_RETRIES));
                    GopeedPrefs.setUserAgent(ctx, textOf(uaInput));
                    GopeedPrefs.setAutoStartTasks(ctx, swAutoStart.isChecked());
                    GopeedPrefs.setAutoCategorize(ctx, swAutoCategorize.isChecked());
                    GopeedPrefs.setAutoExtract(ctx, swAutoExtract.isChecked());
                    GopeedPrefs.setDeleteAfterExtract(ctx, swDeleteExtract.isChecked());

                    // Save Proxy
                    GopeedPrefs.setProxyEnabled(ctx, swProxyEnable.isChecked());
                    View scChip = schemeGroup.findViewById(schemeGroup.getCheckedChipId());
                    if (scChip != null && scChip.getTag() instanceof String) {
                        GopeedPrefs.setProxyScheme(ctx, (String) scChip.getTag());
                    }
                    GopeedPrefs.setProxyHost(ctx, textOf(proxyHostInput));
                    GopeedPrefs.setProxyUsr(ctx, textOf(proxyUsrInput));
                    GopeedPrefs.setProxyPwd(ctx, textOf(proxyPwdInput));

                    // Save BT
                    GopeedPrefs.setBtListenPort(ctx, parseIntSafe(textOf(btPortInput), 0));
                    GopeedPrefs.setBtAutoTorrent(ctx, swAutoTorrent.isChecked());
                    GopeedPrefs.setBtDeleteTorrentAfterDownload(ctx, swDelTorrent.isChecked());
                    GopeedPrefs.setBtSeedKeep(ctx, swSeedKeep.isChecked());
                    GopeedPrefs.setBtSeedRatio(ctx, parseFloatSafe(textOf(seedRatioInput), 0f));
                    GopeedPrefs.setBtSeedTime(ctx, parseIntSafe(textOf(seedTimeInput), 0));
                    GopeedPrefs.setBtTrackersRaw(ctx, textOf(trackersInput));

                    host.runAction(() -> GopeedEngine.get().syncConfig(ctx),
                            ctx.getString(R.string.gopeed_settings_saved));
                })
                .create();
        dialog.setOnShowListener(d -> DialogUtil.keepButtonsHorizontal(dialog));
        dialog.show();
    }

    // --- UI Helpers ---

    @NonNull
    private static MaterialCardView createSectionCard(@NonNull Context ctx) {
        MaterialCardView card = new MaterialCardView(ctx);
        card.setRadius(dp(ctx, 14));
        card.setCardElevation(0f);
        card.setStrokeWidth(dp(ctx, 1));
        card.setStrokeColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, 0));
        card.setCardBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerLow, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(lp);
        return card;
    }

    @NonNull
    private static TextView addDetailRow(@NonNull Context ctx, @NonNull LinearLayout parent,
                                         @NonNull String label, @NonNull String value) {
        TextView lbl = new TextView(ctx);
        lbl.setText(label);
        lbl.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelSmall);
        lbl.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, 0));
        if (parent.getChildCount() > 0) {
            lbl.setPadding(0, dp(ctx, 10), 0, 0);
        }
        parent.addView(lbl);

        TextView val = new TextView(ctx);
        val.setText(value);
        val.setPadding(0, dp(ctx, 2), 0, 0);
        val.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
        val.setTextIsSelectable(true);
        parent.addView(val);
        return val;
    }

    @NonNull
    private static MaterialSwitch addSwitchRow(@NonNull Context ctx, @NonNull LinearLayout parent,
                                               @NonNull String title, boolean checked) {
        MaterialSwitch sw = new MaterialSwitch(ctx);
        sw.setText(title);
        sw.setChecked(checked);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        parent.addView(sw, lp);
        return sw;
    }

    @NonNull
    private static TextInputLayout createInputLayout(@NonNull Context ctx, @NonNull String hint) {
        TextInputLayout til = new TextInputLayout(
                ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        til.setHint(hint);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        til.setLayoutParams(lp);
        return til;
    }

    private static String textOf(@Nullable EditText editText) {
        if (editText == null || editText.getText() == null) return "";
        return editText.getText().toString().trim();
    }

    private static int parseIntSafe(@Nullable String s, int fallback) {
        if (TextUtils.isEmpty(s)) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static float parseFloatSafe(@Nullable String s, float fallback) {
        if (TextUtils.isEmpty(s)) return fallback;
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String safeMsg(@Nullable Throwable t) {
        if (t == null) return "Error";
        String m = t.getMessage();
        return TextUtils.isEmpty(m) ? t.getClass().getSimpleName() : m;
    }

    private static int dp(@NonNull Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
