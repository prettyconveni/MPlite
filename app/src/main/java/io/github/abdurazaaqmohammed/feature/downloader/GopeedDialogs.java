package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final Pattern BATCH_URL_PATTERN = Pattern.compile(
            "(?i)(?:https?|ftp|magnet|ed2k|thunder):[^\\s<>\"'\\u4e00-\\u9fa5]+");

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

        TextView freeSpaceTv = new TextView(ctx);
        freeSpaceTv.setPadding(dp(ctx, 4), dp(ctx, 4), 0, 0);
        freeSpaceTv.setTextSize(12f);
        freeSpaceTv.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        root.addView(freeSpaceTv);

        AtomicReference<AlertDialog> createDialogRef = new AtomicReference<>();
        AtomicBoolean createDialogAlive = new AtomicBoolean(true);
        AtomicInteger resolveSeq = new AtomicInteger(0);
        AtomicLong resolvedSizeBytes = new AtomicLong(-1L);
        AtomicLong lastAvailableBytes = new AtomicLong(-1L);

        Runnable renderFreeSpace = () -> {
            long avail = lastAvailableBytes.get();
            long need = resolvedSizeBytes.get();
            if (avail >= 0L) {
                freeSpaceTv.setVisibility(View.VISIBLE);
                boolean insufficient = need > 0L && need > avail;
                String text = Formatter.formatShortFileSize(ctx, avail) + " free";
                if (insufficient) {
                    text += " (< " + Formatter.formatShortFileSize(ctx, need) + ")";
                }
                freeSpaceTv.setText(text);
                int colorAttr = insufficient
                        ? com.google.android.material.R.attr.colorError
                        : com.google.android.material.R.attr.colorOnSurfaceVariant;
                freeSpaceTv.setTextColor(MaterialColors.getColor(ctx, colorAttr, 0));
            } else {
                freeSpaceTv.setVisibility(View.GONE);
            }
        };

        AtomicReference<String> pendingSpacePath = new AtomicReference<>("");
        Runnable updateFreeSpace = () -> {
            String rawDir = textOf(dirInput);
            if (TextUtils.isEmpty(rawDir)) rawDir = GopeedPrefs.getDownloadDir(ctx);
            final String targetPath = rawDir;
            pendingSpacePath.set(targetPath);
            host.submitIo(() -> {
                long avail = queryAvailableBytes(targetPath);
                mainHandler.post(() -> {
                    AlertDialog d = createDialogRef.get();
                    if (!createDialogAlive.get() || host.isUiDead()
                            || (d != null && !d.isShowing())
                            || !Objects.equals(pendingSpacePath.get(), targetPath)) {
                        return;
                    }
                    lastAvailableBytes.set(avail);
                    renderFreeSpace.run();
                });
            });
        };
        dirInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                mainHandler.removeCallbacks(updateFreeSpace);
                mainHandler.postDelayed(updateFreeSpace, 200L);
            }
        });
        updateFreeSpace.run();

        browseDirBtn.setOnClickListener(v -> showDirectoryPicker(ctx, textOf(dirInput), selected -> {
            dirInput.setText(selected);
            updateFreeSpace.run();
        }));

        // Connections preset chips
        TextView connLabel = new TextView(ctx);
        connLabel.setText(R.string.gopeed_label_connections);
        connLabel.setPadding(0, dp(ctx, 12), 0, dp(ctx, 4));
        connLabel.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0));
        root.addView(connLabel);

        ChipGroup connGroup = new ChipGroup(ctx);
        connGroup.setSingleSelection(true);
        connGroup.setSelectionRequired(false);
        int[] presets = {1, 8, 16, 32, 64, 128, 256};
        int savedConn = GopeedPrefs.getConnections(ctx);
        List<Chip> connChips = new ArrayList<>();
        int selectedChipId = View.NO_ID;
        for (int p : presets) {
            Chip chip = new Chip(ctx);
            chip.setId(View.generateViewId());
            chip.setText(p + "T");
            chip.setTag(p);
            chip.setCheckable(true);
            connGroup.addView(chip);
            connChips.add(chip);
            if (p == savedConn) selectedChipId = chip.getId();
        }
        if (selectedChipId != View.NO_ID) {
            connGroup.check(selectedChipId);
        }
        root.addView(connGroup);

        TextInputLayout customConnLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_custom_connections));
        TextInputEditText customConnInput = new TextInputEditText(customConnLayout.getContext());
        customConnInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        customConnInput.setText(String.valueOf(savedConn));
        customConnLayout.addView(customConnInput);
        root.addView(customConnLayout);

        AtomicBoolean syncingConn = new AtomicBoolean(false);
        java.util.function.IntConsumer selectConnections = target -> {
            int clamped = Math.max(1, Math.min(256, target));
            syncingConn.set(true);
            customConnInput.setText(String.valueOf(clamped));
            int matchId = View.NO_ID;
            for (Chip c : connChips) {
                if (c.getTag() instanceof Integer && (Integer) c.getTag() == clamped) {
                    matchId = c.getId();
                    break;
                }
            }
            if (matchId != View.NO_ID) {
                connGroup.check(matchId);
            } else {
                connGroup.clearCheck();
            }
            syncingConn.set(false);
        };
        connGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (syncingConn.get() || checkedIds.isEmpty()) return;
            View c = group.findViewById(checkedIds.get(0));
            if (c != null && c.getTag() instanceof Integer) {
                syncingConn.set(true);
                customConnInput.setText(String.valueOf(c.getTag()));
                syncingConn.set(false);
            }
        });
        customConnInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (syncingConn.get()) return;
                int v = parseIntSafe(s != null ? s.toString() : "", -1);
                syncingConn.set(true);
                int matchId = View.NO_ID;
                for (Chip c : connChips) {
                    if (c.getTag() instanceof Integer && (Integer) c.getTag() == v) {
                        matchId = c.getId();
                        break;
                    }
                }
                if (matchId != View.NO_ID) connGroup.check(matchId);
                else connGroup.clearCheck();
                syncingConn.set(false);
            }
        });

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

        TextInputLayout extraHeadersLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_extra_headers));
        TextInputEditText extraHeadersInput = new TextInputEditText(extraHeadersLayout.getContext());
        extraHeadersInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        extraHeadersInput.setMinLines(2);
        extraHeadersInput.setMaxLines(4);
        if (initialHeaders != null && !initialHeaders.isEmpty()) {
            StringBuilder ex = new StringBuilder();
            for (Map.Entry<String, String> e : initialHeaders.entrySet()) {
                String k = e.getKey();
                if (k == null || "Referer".equalsIgnoreCase(k) || "Cookie".equalsIgnoreCase(k)
                        || "User-Agent".equalsIgnoreCase(k)) continue;
                if (ex.length() > 0) ex.append('\n');
                ex.append(k).append(": ").append(e.getValue());
            }
            if (ex.length() > 0) extraHeadersInput.setText(ex.toString());
        }
        extraHeadersLayout.addView(extraHeadersInput);
        advancedContainer.addView(extraHeadersLayout);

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
                resolveSeq.incrementAndGet();
                resolveBtn.setEnabled(true);
                resolvedIdRef.set(null);
                resolvedSizeBytes.set(-1L);
                renderFreeSpace.run();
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
                resolveSeq.incrementAndGet();
                resolveBtn.setEnabled(true);
                resolvedIdRef.set(null);
                resolvedSizeBytes.set(-1L);
                renderFreeSpace.run();
            }
        };
        urlInput.addTextChangedListener(invalidateResolveWatcher);
        refInput.addTextChangedListener(invalidateResolveWatcher);
        cookieInput.addTextChangedListener(invalidateResolveWatcher);
        uaInput.addTextChangedListener(invalidateResolveWatcher);
        extraHeadersInput.addTextChangedListener(invalidateResolveWatcher);
        skipCertCheck.setOnCheckedChangeListener((b, c) -> {
            resolveSeq.incrementAndGet();
            resolveBtn.setEnabled(true);
            resolvedIdRef.set(null);
            resolvedSizeBytes.set(-1L);
            renderFreeSpace.run();
        });

        java.util.function.Function<String, Boolean> applyCurlIfDetected = rawText -> {
            GopeedEngine.ParsedCurl parsed = GopeedEngine.parseCurlCommand(rawText);
            if (parsed == null) return false;
            urlInput.setText(parsed.url);
            refInput.setText("");
            cookieInput.setText("");
            uaInput.setText("");
            extraHeadersInput.setText("");
            skipCertCheck.setChecked(false);
            if (!TextUtils.isEmpty(parsed.referer)) refInput.setText(parsed.referer);
            if (!TextUtils.isEmpty(parsed.cookie)) cookieInput.setText(parsed.cookie);
            if (!TextUtils.isEmpty(parsed.userAgent)) uaInput.setText(parsed.userAgent);
            if (!TextUtils.isEmpty(parsed.extraHeaders)) extraHeadersInput.setText(parsed.extraHeaders);
            if (parsed.skipVerifyCert) skipCertCheck.setChecked(true);
            if (!TextUtils.isEmpty(parsed.referer) || !TextUtils.isEmpty(parsed.cookie)
                    || !TextUtils.isEmpty(parsed.userAgent) || !TextUtils.isEmpty(parsed.extraHeaders)
                    || parsed.skipVerifyCert) {
                advancedContainer.setVisibility(View.VISIBLE);
                updateAdvancedLabel.run();
            }
            host.showToast(ctx.getString(R.string.gopeed_curl_imported));
            return true;
        };

        if (!TextUtils.isEmpty(initialUrl) && GopeedEngine.parseCurlCommand(initialUrl) != null) {
            applyCurlIfDetected.apply(initialUrl);
        }

        Runnable doResolve = () -> {
            String rawUrl = textOf(urlInput);
            if (applyCurlIfDetected.apply(rawUrl)) {
                rawUrl = textOf(urlInput);
            }
            if (TextUtils.isEmpty(rawUrl)) {
                host.showToast(ctx.getString(R.string.gopeed_err_empty_url));
                return;
            }
            final int seq = resolveSeq.incrementAndGet();
            resolveBtn.setEnabled(false);
            resolveStatus.setVisibility(View.VISIBLE);
            resolveStatus.setText(R.string.gopeed_resolving);
            Map<String, String> headers = GopeedEngine.buildHeaders(
                    textOf(refInput), textOf(cookieInput), textOf(uaInput), textOf(extraHeadersInput));
            boolean skipCert = skipCertCheck.isChecked();
            final String resolveTarget = rawUrl;
            boolean submitted = host.submitIo(() -> {
                try {
                    GopeedModels.ResolveResult res = GopeedEngine.get().resolve(ctx, resolveTarget, headers, skipCert);
                    mainHandler.post(() -> {
                        AlertDialog d = createDialogRef.get();
                        if (!createDialogAlive.get() || host.isUiDead()
                                || (d != null && !d.isShowing())
                                || resolveSeq.get() != seq) {
                            return;
                        }
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(res.id);
                        filesContainer.removeAllViews();
                        fileCheckBoxes.clear();
                        resolvedFiles.clear();
                        if (res.res != null) {
                            long totalResolvedSize = res.res.size;
                            if (totalResolvedSize <= 0L && res.res.files != null) {
                                long sum = 0L;
                                for (GopeedModels.FileInfo fi : res.res.files) {
                                    if (fi != null && fi.size > 0L) sum += fi.size;
                                }
                                totalResolvedSize = sum;
                            }
                            resolvedSizeBytes.set(totalResolvedSize > 0L ? totalResolvedSize : -1L);
                            renderFreeSpace.run();

                            String sizeText = res.res.size > 0
                                    ? Formatter.formatShortFileSize(ctx, res.res.size)
                                    : ctx.getString(R.string.gopeed_unknown_size);
                            String rangeTag = res.res.range
                                    ? ctx.getString(R.string.gopeed_range_supported)
                                    : ctx.getString(R.string.gopeed_range_unsupported);
                            String smartHint = "";
                            if (GopeedPrefs.isSmartConnections(ctx) || !res.res.range) {
                                int rec = GopeedPrefs.recommendConnections(
                                        res.res.size, res.res.range, GopeedPrefs.getConnections(ctx));
                                selectConnections.accept(rec);
                                smartHint = " · " + ctx.getString(R.string.gopeed_smart_conn_applied, rec);
                            }
                            resolveStatus.setText(sizeText + " · " + rangeTag + smartHint);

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
                                    for (CheckBox cb : fileCheckBoxes) {
                                        if (cb.isChecked()) {
                                            count++;
                                            if (cb.getTag() instanceof Integer) {
                                                int idx = (Integer) cb.getTag();
                                                if (idx >= 0 && idx < resolvedFiles.size() && resolvedFiles.get(idx) != null) {
                                                    totalBytes += Math.max(0L, resolvedFiles.get(idx).size);
                                                }
                                            }
                                        }
                                    }
                                    resolvedSizeBytes.set(totalBytes > 0L ? totalBytes : -1L);
                                    renderFreeSpace.run();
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
                        AlertDialog d = createDialogRef.get();
                        if (!createDialogAlive.get() || host.isUiDead()
                                || (d != null && !d.isShowing())
                                || resolveSeq.get() != seq) {
                            return;
                        }
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(null);
                        resolvedSizeBytes.set(-1L);
                        renderFreeSpace.run();
                        resolveStatus.setText(ctx.getString(R.string.gopeed_resolve_failed, safeMsg(t)));
                    });
                }
            });
            if (!submitted && resolveSeq.get() == seq) {
                resolveBtn.setEnabled(true);
            }
        };

        resolveBtn.setOnClickListener(v -> doResolve.run());
        pasteBtn.setOnClickListener(v -> {
            String rawClip = MPliteDownloadReceiverActivity.readClipboardRawText(ctx);
            boolean isBatch = modeGroup.getCheckedChipId() == batchChip.getId();
            if (isBatch) {
                if (!TextUtils.isEmpty(rawClip) && !rawClip.trim().isEmpty()) {
                    urlInput.setText(rawClip);
                } else {
                    host.showToast(ctx.getString(R.string.gopeed_clipboard_no_url));
                }
                return;
            }
            if (applyCurlIfDetected.apply(rawClip)) {
                return;
            }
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
        createDialogRef.set(dialog);
        dialog.setOnDismissListener(d -> {
            createDialogAlive.set(false);
            resolveSeq.incrementAndGet();
            mainHandler.removeCallbacksAndMessages(null);
        });

        dialog.setOnShowListener(d -> {
            DialogUtil.keepButtonsHorizontal(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                boolean isBatch = modeGroup.getCheckedChipId() == batchChip.getId();
                String rawUrlText = textOf(urlInput);
                if (!isBatch && applyCurlIfDetected.apply(rawUrlText)) {
                    rawUrlText = textOf(urlInput);
                }
                if (TextUtils.isEmpty(rawUrlText)) {
                    host.showToast(ctx.getString(R.string.gopeed_err_empty_url));
                    return;
                }
                String saveDir = textOf(dirInput);
                if (TextUtils.isEmpty(saveDir)) {
                    saveDir = GopeedPrefs.getDownloadDir(ctx);
                }
                int connections = Math.max(1, Math.min(256,
                        parseIntSafe(textOf(customConnInput), GopeedPrefs.getConnections(ctx))));
                Map<String, String> headers = GopeedEngine.buildHeaders(
                        textOf(refInput), textOf(cookieInput), textOf(uaInput), textOf(extraHeadersInput));
                boolean skipCert = skipCertCheck.isChecked();
                boolean autoExtract = autoExtractCheck.isChecked();

                final String finalSaveDir = saveDir;
                final int finalConnections = connections;

                if (isBatch) {
                    List<String> urls = extractBatchUrls(rawUrlText);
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
                                if (createDialogAlive.get() && dialog.isShowing()) {
                                    dialog.dismiss();
                                }
                                host.showToast(ctx.getString(R.string.gopeed_batch_started, count));
                                host.onTaskCreated();
                            });
                        } catch (Throwable t) {
                            mainHandler.post(() -> {
                                if (host.isUiDead()) return;
                                if (createDialogAlive.get() && dialog.isShowing()) {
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
                        host.showToast(ctx.getString(R.string.file_tools_no_files));
                        return;
                    }
                }
                final String rid = resolvedIdRef.get();
                final String finalRawUrl = rawUrlText;
                final List<Integer> finalSelected = selectedFiles;
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

                boolean submitted = host.submitIo(() -> {
                    try {
                        GopeedEngine.get().createTask(
                                ctx, rid, finalRawUrl, headers, fileName,
                                finalSaveDir, finalConnections, finalSelected, skipCert, autoExtract);
                        mainHandler.post(() -> {
                            if (host.isUiDead()) return;
                            if (createDialogAlive.get() && dialog.isShowing()) dialog.dismiss();
                            host.showToast(ctx.getString(R.string.gopeed_task_started));
                            host.onTaskCreated();
                        });
                    } catch (Throwable t) {
                        mainHandler.post(() -> {
                            if (host.isUiDead()) return;
                            if (createDialogAlive.get() && dialog.isShowing()) {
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

        SpeedSparklineView sparkline = new SpeedSparklineView(ctx);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 56));
        spLp.topMargin = dp(ctx, 10);
        sparkline.setVisibility(View.GONE);
        progBox.addView(sparkline, spLp);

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

        // Error card (visible only on error, tap or button copies full error)
        MaterialCardView errCard = createSectionCard(ctx);
        errCard.setCardBackgroundColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorErrorContainer, 0));
        LinearLayout errBox = new LinearLayout(ctx);
        errBox.setOrientation(LinearLayout.VERTICAL);
        errBox.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 10));
        TextView errText = new TextView(ctx);
        errText.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnErrorContainer, 0));
        errBox.addView(errText);
        MaterialButton btnCopyError = new MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle);
        btnCopyError.setText(android.R.string.copy);
        btnCopyError.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnErrorContainer, 0));
        LinearLayout.LayoutParams copyErrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        copyErrLp.gravity = Gravity.END;
        errBox.addView(btnCopyError, copyErrLp);
        errCard.addView(errBox);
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
        LinearLayout.LayoutParams rowLp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp1.topMargin = dp(ctx, 6);
        actionBox.addView(secondaryRow1, rowLp1);

        MaterialButton btnOpenOrLocate = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams row1Lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        secondaryRow1.addView(btnOpenOrLocate, row1Lp1);

        MaterialButton btnShareOrDir = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams row1Lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row1Lp2.setMarginStart(dp(ctx, 8));
        secondaryRow1.addView(btnShareOrDir, row1Lp2);

        LinearLayout secondaryRow2 = new LinearLayout(ctx);
        secondaryRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp2.topMargin = dp(ctx, 6);
        actionBox.addView(secondaryRow2, rowLp2);

        MaterialButton btnCopyUrl = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnCopyUrl.setText(R.string.gopeed_action_copy_url);
        LinearLayout.LayoutParams row2Lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        secondaryRow2.addView(btnCopyUrl, row2Lp1);

        MaterialButton btnRedownload = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnRedownload.setText(R.string.gopeed_action_redownload);
        LinearLayout.LayoutParams row2Lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row2Lp2.setMarginStart(dp(ctx, 8));
        secondaryRow2.addView(btnRedownload, row2Lp2);

        AlertDialog dialog = BaseDialog.builder(ctx)
                .setTitle(initialItem.getDisplayName())
                .setView(scroll)
                .setNegativeButton(R.string.gopeed_action_delete, (d, w) -> host.showDeleteConfirmDialog(currentRef.get()))
                .setPositiveButton(android.R.string.ok, null)
                .create();

        AtomicReference<String> cachedResolvedPath = new AtomicReference<>(null);
        AtomicBoolean cachedIsFile = new AtomicBoolean(false);
        AtomicReference<String> lastFileCheckKey = new AtomicReference<>(null);
        AtomicReference<Runnable> bindUiRef = new AtomicReference<>(null);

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
            int cfgConn = item.getConfiguredConnections();
            String connSuffix = (!item.isBitTorrent() && cfgConn > 0) ? (" · " + cfgConn + "T") : "";
            statusHeader.setText(proto + connSuffix + " · " + stateStr + (pct >= 0 ? (" · " + pct + "%") : ""));

            if (pct >= 0) {
                progressBar.setProgressCompat(pct, false);
            } else if (item.isRunning()) {
                if (!progressBar.isIndeterminate()) {
                    progressBar.setVisibility(View.INVISIBLE);
                    progressBar.setIndeterminate(true);
                    progressBar.setVisibility(View.VISIBLE);
                }
            } else {
                progressBar.setProgressCompat(0, false);
            }

            long total = item.getTotalSize();
            long dl = item.getDownloadedSize();
            long speed = item.getSpeed();
            long ulSpeed = item.getUploadSpeed();
            long avgSpeed = item.getAverageSpeed();
            long usedMs = item.getUsedTimeMs();
            if (item.isRunning() || speed > 0L) {
                sparkline.setVisibility(View.VISIBLE);
            }
            String dlStr = Formatter.formatShortFileSize(ctx, dl);
            String totalStr = total > 0 ? Formatter.formatShortFileSize(ctx, total) : ctx.getString(R.string.gopeed_unknown_size);
            StringBuilder mb = new StringBuilder();
            mb.append(ctx.getString(R.string.gopeed_detail_progress_line, dlStr, totalStr));
            if (!item.isBitTorrent()) {
                String rangeBadge = item.isRangeSupported()
                        ? ctx.getString(R.string.gopeed_range_supported)
                        : ctx.getString(R.string.gopeed_range_unsupported);
                mb.append("\n").append(rangeBadge);
                if (cfgConn > 0) {
                    mb.append(" · ").append(ctx.getString(R.string.gopeed_detail_threads_badge, cfgConn));
                }
            }
            if (item.isRunning()) {
                mb.append("\n").append(ctx.getString(R.string.gopeed_detail_speed_line,
                        Formatter.formatShortFileSize(ctx, speed) + "/s"));
                long peak = sparkline.getPeakBytesPerSec();
                if (peak > 0L) {
                    mb.append(" · ").append(ctx.getString(R.string.gopeed_detail_peak_speed,
                            Formatter.formatShortFileSize(ctx, peak) + "/s"));
                }
                String eta = GopeedDownloaderActivity.formatEtaStatic(Math.max(0L, total - dl), speed);
                if (!TextUtils.isEmpty(eta)) {
                    mb.append(" · ").append(ctx.getString(R.string.gopeed_status_eta, eta));
                }
            }
            if (avgSpeed > 0L || usedMs >= 1000L) {
                String avgStr = Formatter.formatShortFileSize(ctx, avgSpeed) + "/s";
                String elapsedStr = formatDuration(usedMs);
                mb.append("\n").append(ctx.getString(R.string.gopeed_detail_avg_elapsed, avgStr, elapsedStr));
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
                View.OnClickListener copyErrListener = v -> host.copyToClipboard(errMsg);
                errCard.setOnClickListener(copyErrListener);
                errText.setOnClickListener(copyErrListener);
                btnCopyError.setOnClickListener(copyErrListener);
            } else {
                errCard.setVisibility(View.GONE);
            }

            // Avoid disk I/O on every 1s UI refresh; resolve file path / existence asynchronously only on state change.
            String checkKey = item.status + "|" + item.getSaveDir() + "|" + item.getDisplayName();
            if (!Objects.equals(lastFileCheckKey.get(), checkKey)) {
                lastFileCheckKey.set(checkKey);
                final GopeedModels.TaskItem snapshot = item;
                host.submitIo(() -> {
                    String rp = snapshot.getResolvedFilePath();
                    boolean existsFile = !TextUtils.isEmpty(rp) && new File(rp).isFile();
                    cachedResolvedPath.set(rp);
                    cachedIsFile.set(existsFile);
                    mainHandler.post(() -> {
                        if (!dialogAlive.get() || host.isUiDead() || !dialog.isShowing()) return;
                        Runnable r = bindUiRef.get();
                        if (r != null) r.run();
                    });
                });
            }

            String resolvedPath = cachedResolvedPath.get();
            boolean isFile = cachedIsFile.get();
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
                if (isFile && f != null && GopeedDownloaderActivity.isApkLike(f.getName())) {
                    btnToggle.setText(R.string.gopeed_action_install_apk);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (ctx instanceof android.app.Activity act) {
                            MPliteInstallerXBridge.installFile(act, f);
                        } else {
                            host.openFileExternally(f);
                        }
                    });
                } else if (isFile && f != null) {
                    btnToggle.setText(R.string.gopeed_action_open_file);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        host.openFileExternally(f);
                    });
                } else {
                    btnToggle.setText(R.string.shared_entry_locate);
                    btnToggle.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (!"-".equals(savePath)) host.locateInFileManager(savePath);
                    });
                }
                btnOpenOrLocate.setText(R.string.shared_entry_locate);
                btnOpenOrLocate.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (!"-".equals(savePath)) host.locateInFileManager(savePath);
                });
                btnShareOrDir.setVisibility(View.VISIBLE);
                btnShareOrDir.setText(R.string.gopeed_action_share);
                btnShareOrDir.setEnabled(isFile && f != null);
                btnShareOrDir.setOnClickListener(v -> {
                    if (isFile && f != null) {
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
                showTuneRedownloadDialog(host, item);
            });
        };
        bindUiRef.set(bindUi);

        Runnable statsPoller = new Runnable() {
            @Override
            public void run() {
                if (!dialogAlive.get() || host.isUiDead() || !dialog.isShowing()) return;
                GopeedModels.TaskItem latest = host.findLatestTask(initialItem.id);
                if (latest != null) {
                    currentRef.set(latest);
                }
                GopeedModels.TaskItem cur = currentRef.get();
                if (cur != null && (cur.isRunning() || cur.getSpeed() > 0L)) {
                    sparkline.setVisibility(View.VISIBLE);
                    sparkline.addSample(cur.getSpeed());
                }
                if (latest != null) {
                    bindUi.run();
                }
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

        ChipGroup settingsConnChips = new ChipGroup(ctx);
        settingsConnChips.setSingleSelection(true);
        int[] presetConns = {8, 16, 32, 64, 128, 256};
        int curConn = GopeedPrefs.getConnections(ctx);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(ctx, 8);
        settingsConnChips.setLayoutParams(scLp);

        TextInputLayout connLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_settings_connections));
        TextInputEditText connInput = new TextInputEditText(connLayout.getContext());
        connInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        connInput.setText(String.valueOf(curConn));
        connLayout.addView(connInput);
        for (int p : presetConns) {
            Chip chip = new Chip(ctx);
            chip.setId(View.generateViewId());
            chip.setText(p + "T");
            chip.setTag(p);
            chip.setCheckable(true);
            settingsConnChips.addView(chip);
            if (p == curConn) settingsConnChips.check(chip.getId());
        }
        settingsConnChips.setOnCheckedStateChangeListener((g, ids) -> {
            if (!ids.isEmpty()) {
                View c = g.findViewById(ids.get(0));
                if (c != null && c.getTag() instanceof Integer) {
                    connInput.setText(String.valueOf(c.getTag()));
                }
            }
        });
        tabGeneral.addView(settingsConnChips);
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

        MaterialSwitch swSmartConn = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_smart_connections), GopeedPrefs.isSmartConnections(ctx));
        MaterialSwitch swWifiOnly = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_wifi_only), GopeedPrefs.isWifiOnly(ctx));
        MaterialSwitch swAutoResumeNet = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_auto_resume_network), GopeedPrefs.isAutoResumeNetwork(ctx));
        MaterialSwitch swServerCtime = addSwitchRow(ctx, tabGeneral,
                ctx.getString(R.string.gopeed_settings_use_server_ctime), GopeedPrefs.isUseServerCtime(ctx));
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

        AtomicReference<AlertDialog> settingsDialogRef = new AtomicReference<>();
        AtomicBoolean settingsAlive = new AtomicBoolean(true);

        Runnable refreshApiState = () -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().getApiServerState(ctx);
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        apiStateTv.setText(TextUtils.isEmpty(st) ? "-" : st);
                    }
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        apiStateTv.setText(safeMsg(t));
                    }
                });
            }
        });
        btnStartApi.setOnClickListener(v -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().startApiServer(ctx);
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        apiStateTv.setText(st);
                    }
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        host.showToast(safeMsg(t));
                    }
                });
            }
        }));
        btnStopApi.setOnClickListener(v -> host.submitIo(() -> {
            try {
                String st = GopeedEngine.get().stopApiServer(ctx);
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        apiStateTv.setText(st);
                    }
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    AlertDialog d = settingsDialogRef.get();
                    if (settingsAlive.get() && !host.isUiDead() && d != null && d.isShowing()) {
                        host.showToast(safeMsg(t));
                    }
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
                    GopeedPrefs.setSmartConnections(ctx, swSmartConn.isChecked());
                    GopeedPrefs.setWifiOnly(ctx, swWifiOnly.isChecked());
                    GopeedPrefs.setAutoResumeNetwork(ctx, swAutoResumeNet.isChecked());
                    GopeedDownloadService.evaluateNetworkPolicy(ctx);
                    GopeedPrefs.setUseServerCtime(ctx, swServerCtime.isChecked());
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
        settingsDialogRef.set(dialog);
        dialog.setOnDismissListener(d -> {
            settingsAlive.set(false);
            mainHandler.removeCallbacksAndMessages(null);
        });
        dialog.setOnShowListener(d -> DialogUtil.keepButtonsHorizontal(dialog));
        dialog.show();
    }

    static void showTuneRedownloadDialog(@NonNull Host host, @NonNull GopeedModels.TaskItem item) {
        Context ctx = host.getContext();
        int pad = dp(ctx, 16);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(ctx, 10), pad, dp(ctx, 8));

        TextInputLayout urlLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_url));
        TextInputEditText urlInput = new TextInputEditText(urlLayout.getContext());
        urlInput.setText(item.getUrl());
        urlInput.setMaxLines(4);
        urlLayout.addView(urlInput);
        box.addView(urlLayout);

        int currentConn = item.getConfiguredConnections();
        if (currentConn <= 0) currentConn = GopeedPrefs.getConnections(ctx);

        TextView lbl = new TextView(ctx);
        lbl.setText(R.string.gopeed_label_connections);
        lbl.setPadding(0, dp(ctx, 12), 0, dp(ctx, 4));
        box.addView(lbl);

        ChipGroup group = new ChipGroup(ctx);
        group.setSingleSelection(true);
        int[] presets = {1, 8, 16, 32, 64, 128, 256};
        TextInputLayout connLayout = createInputLayout(ctx, ctx.getString(R.string.gopeed_hint_custom_connections));
        TextInputEditText connInput = new TextInputEditText(connLayout.getContext());
        connInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        connInput.setText(String.valueOf(currentConn));
        connLayout.addView(connInput);

        for (int p : presets) {
            Chip chip = new Chip(ctx);
            chip.setId(View.generateViewId());
            chip.setText(p + "T");
            chip.setTag(p);
            chip.setCheckable(true);
            group.addView(chip);
            if (p == currentConn) group.check(chip.getId());
        }
        group.setOnCheckedStateChangeListener((g, ids) -> {
            if (!ids.isEmpty()) {
                View c = g.findViewById(ids.get(0));
                if (c != null && c.getTag() instanceof Integer) {
                    connInput.setText(String.valueOf(c.getTag()));
                }
            }
        });
        box.addView(group);
        box.addView(connLayout);

        AlertDialog d = BaseDialog.builder(ctx)
                .setTitle(R.string.gopeed_tune_redownload_title)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.gopeed_action_redownload, (dialog, which) -> {
                    String newUrl = textOf(urlInput);
                    int newConn = Math.max(1, Math.min(256,
                            parseIntSafe(textOf(connInput), GopeedPrefs.getConnections(ctx))));
                    host.runAction(() -> GopeedEngine.get().redownloadTask(ctx, item, newUrl, newConn),
                            ctx.getString(R.string.gopeed_task_started));
                })
                .create();
        d.setOnShowListener(di -> DialogUtil.keepButtonsHorizontal(d));
        d.show();
    }

    @NonNull
    private static String formatDuration(long ms) {
        long secs = Math.max(0L, ms / 1000L);
        if (secs < 60L) return secs + "s";
        long mins = secs / 60L;
        long remSecs = secs % 60L;
        if (mins < 60L) return String.format(Locale.US, "%dm %02ds", mins, remSecs);
        long hours = mins / 60L;
        long remMins = mins % 60L;
        return String.format(Locale.US, "%dh %02dm", hours, remMins);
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

    @NonNull
    private static List<String> extractBatchUrls(@NonNull String raw) {
        Set<String> unique = new LinkedHashSet<>();
        Matcher m = BATCH_URL_PATTERN.matcher(raw);
        while (m.find()) {
            String u = m.group().trim();
            while (!u.isEmpty()) {
                char last = u.charAt(u.length() - 1);
                if (last == ',' || last == ';' || last == '\'' || last == '"' || last == '>'
                        || last == ')' || last == ']' || last == '}') {
                    u = u.substring(0, u.length() - 1);
                } else {
                    break;
                }
            }
            if (!u.isEmpty()) {
                String normalized = MPliteDownloadReceiverActivity.normalizeSpecialScheme(u);
                if (!TextUtils.isEmpty(normalized)) {
                    unique.add(normalized);
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private static long queryAvailableBytes(@Nullable String dirPath) {
        if (TextUtils.isEmpty(dirPath)) return -1L;
        try {
            File probe = new File(dirPath);
            while (probe != null && !probe.exists()) {
                probe = probe.getParentFile();
            }
            if (probe == null || !probe.exists()) return -1L;
            StatFs statFs = new StatFs(probe.getAbsolutePath());
            return statFs.getAvailableBytes();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static int dp(@NonNull Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
