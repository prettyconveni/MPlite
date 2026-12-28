package io.github.abdurazaaqmohammed.feature.system;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.system.shell.CommandShellActivity;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;

/**
 * Rich Material 3 launcher dialog for executing {@code .sh} scripts with
 * live script preview, shebang/CRLF/BOM inspection, privilege channel selection
 * (Auto / Root / Shizuku / Standard), interpreter selection, CLI arguments,
 * custom environment variables, and Command Shell / Editor hand-off.
 */
public final class ShellScriptLaunchDialog {

    public interface EditCallback {
        void onEditScript(@NonNull File readable, @Nullable File original);
    }

    private static final class ScriptInspection {
        String shebang = "";
        String preview = "";
        boolean hasCrlf = false;
        boolean hasBom = false;
        boolean isElf = false;
        long sizeBytes = 0L;
        int lineCount = 0;
    }

    private ShellScriptLaunchDialog() {}

    public static void show(@NonNull Context context,
                            @NonNull File readable,
                            @Nullable File original,
                            @Nullable String fileName,
                            @Nullable EditCallback editCallback) {
        final File displayFile = original != null ? original : readable;
        final String resolvedName = !TextUtils.isEmpty(fileName) ? fileName : displayFile.getName();
        final String scriptKeyPath = displayFile.getAbsolutePath();

        boolean rootAvailable = false;
        boolean rootModeDefault = false;
        boolean shizukuReady = false;
        try {
            rootModeDefault = PrivilegeManager.Root.isRootMode(context);
            rootAvailable = rootModeDefault || PrivilegeManager.Root.isRootAvailable(context);
        } catch (Throwable ignored) {}
        try {
            shizukuReady = PrivilegeManager.Shizuku.ready();
        } catch (Throwable ignored) {}

        ScriptInspection info = inspectScript(readable);

        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dc = builder.getContext();
        float d = dc.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * d + 0.5f);
        int onSurface = ThemeRegistry.onSurfaceColor(dc, ThemeRegistry.elevatedSurfaceColor(dc));
        int muted = (onSurface & 0x00FFFFFF) | 0xAA000000;

        ScrollView scroll = new ScrollView(dc);
        LinearLayout root = new LinearLayout(dc);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, (int) (8 * d), pad, (int) (4 * d));
        scroll.addView(root);

        // 1. Metadata header card
        LinearLayout metaCard = new LinearLayout(dc);
        metaCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable metaBg = new GradientDrawable();
        metaBg.setColor((onSurface & 0x00FFFFFF) | 0x10000000);
        metaBg.setCornerRadius(12 * d);
        metaCard.setBackground(metaBg);
        metaCard.setPadding((int) (12 * d), (int) (10 * d), (int) (12 * d), (int) (10 * d));

        TextView pathTv = new TextView(dc);
        pathTv.setText(displayFile.getAbsolutePath());
        pathTv.setTextSize(11.5f);
        pathTv.setTextColor(muted);
        pathTv.setTypeface(Typeface.MONOSPACE);
        metaCard.addView(pathTv);

        StringBuilder badges = new StringBuilder();
        badges.append(Formatter.formatShortFileSize(context, info.sizeBytes));
        if (!info.isElf && info.lineCount > 0) {
            badges.append(" · ").append(info.lineCount).append(" lines");
        }
        if (info.isElf) {
            badges.append(" · ELF");
        } else if (!info.shebang.isEmpty()) {
            badges.append(" · ").append(info.shebang);
        }
        if (info.hasCrlf) {
            badges.append(" · CRLF->LF");
        }
        if (info.hasBom) {
            badges.append(" · BOM");
        }
        TextView metaTv = new TextView(dc);
        metaTv.setText(badges.toString());
        metaTv.setTextSize(11.5f);
        metaTv.setTextColor(onSurface);
        metaTv.setPadding(0, (int) (4 * d), 0, 0);
        AppFont.applyTo(metaTv);
        metaCard.addView(metaTv);

        root.addView(metaCard);

        // 2. Collapsible script preview
        if (!info.isElf && !info.preview.isEmpty()) {
            TextView previewToggle = new TextView(dc);
            previewToggle.setText(context.getString(R.string.sh_preview_toggle_show));
            previewToggle.setTextSize(12.5f);
            previewToggle.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                    dc, com.google.android.material.R.attr.colorPrimary, 0xFF6750A4));
            previewToggle.setPadding(0, (int) (10 * d), 0, (int) (4 * d));
            AppFont.applyTo(previewToggle);
            root.addView(previewToggle);

            TextView previewTv = new TextView(dc);
            previewTv.setText(info.preview);
            previewTv.setTypeface(Typeface.MONOSPACE);
            previewTv.setTextSize(11f);
            previewTv.setTextColor(onSurface);
            GradientDrawable codeBg = new GradientDrawable();
            codeBg.setColor(com.google.android.material.color.MaterialColors.getColor(
                    dc, com.google.android.material.R.attr.colorSurfaceContainerHighest,
                    (onSurface & 0x00FFFFFF) | 0x16000000));
            codeBg.setStroke(Math.max(1, (int) d),
                    com.google.android.material.color.MaterialColors.getColor(
                            dc, com.google.android.material.R.attr.colorOutlineVariant,
                            (onSurface & 0x00FFFFFF) | 0x28000000));
            codeBg.setCornerRadius(10 * d);
            previewTv.setBackground(codeBg);
            previewTv.setPadding((int) (10 * d), (int) (8 * d), (int) (10 * d), (int) (8 * d));
            previewTv.setVisibility(View.GONE);
            root.addView(previewTv);

            previewToggle.setOnClickListener(v -> {
                boolean show = previewTv.getVisibility() != View.VISIBLE;
                previewTv.setVisibility(show ? View.VISIBLE : View.GONE);
                previewToggle.setText(show
                        ? context.getString(R.string.sh_preview_toggle_hide)
                        : context.getString(R.string.sh_preview_toggle_show));
            });
        }

        // 3. Privilege Channel Spinner
        TextView modeLabel = makeSectionLabel(dc, context.getString(R.string.sh_exec_channel), onSurface, d);
        root.addView(modeLabel);

        final List<String> modeKeys = new ArrayList<>();
        final List<String> modeLabels = new ArrayList<>();
        modeKeys.add(TerminalPrefs.MODE_AUTO);
        modeLabels.add(context.getString(R.string.sh_channel_auto));
        if (rootAvailable) {
            modeKeys.add(TerminalPrefs.MODE_ROOT);
            modeLabels.add(context.getString(R.string.sh_channel_root));
        }
        if (shizukuReady) {
            modeKeys.add(TerminalPrefs.MODE_SHIZUKU);
            modeLabels.add(context.getString(R.string.sh_channel_shizuku));
        }
        modeKeys.add(TerminalPrefs.MODE_STANDARD);
        modeLabels.add(context.getString(R.string.sh_channel_standard));

        Spinner modeSpinner = new Spinner(dc);
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<>(dc,
                android.R.layout.simple_spinner_dropdown_item, modeLabels);
        modeSpinner.setAdapter(modeAdapter);
        String savedMode = TerminalPrefs.getLastScriptMode(context, scriptKeyPath);
        if (savedMode == null) {
            savedMode = rootModeDefault && rootAvailable ? TerminalPrefs.MODE_ROOT : TerminalPrefs.MODE_AUTO;
        }
        int modeIdx = modeKeys.indexOf(savedMode);
        if (modeIdx >= 0) modeSpinner.setSelection(modeIdx);
        root.addView(modeSpinner);

        // 4. Interpreter Spinner
        TextView interpLabel = makeSectionLabel(dc, context.getString(R.string.sh_interpreter_label), onSurface, d);
        root.addView(interpLabel);

        final String[] interpKeys = new String[]{
                TerminalPrefs.INTERP_AUTO,
                TerminalPrefs.INTERP_SH,
                TerminalPrefs.INTERP_BASH,
                TerminalPrefs.INTERP_ASH,
                TerminalPrefs.INTERP_MKSH,
                TerminalPrefs.INTERP_DIRECT
        };
        final String[] interpLabels = new String[]{
                context.getString(R.string.sh_interpreter_auto),
                "/system/bin/sh",
                "bash",
                "ash",
                "mksh",
                context.getString(R.string.sh_interpreter_direct)
        };
        Spinner interpSpinner = new Spinner(dc);
        interpSpinner.setAdapter(new ArrayAdapter<>(dc,
                android.R.layout.simple_spinner_dropdown_item, interpLabels));
        String savedInterp = TerminalPrefs.getLastScriptInterpreter(context, scriptKeyPath);
        for (int i = 0; i < interpKeys.length; i++) {
            if (interpKeys[i].equals(savedInterp)) {
                interpSpinner.setSelection(i);
                break;
            }
        }
        root.addView(interpSpinner);

        // 5. CLI Arguments Input
        TextInputLayout argsTil = new TextInputLayout(dc, null,
                com.google.android.material.R.attr.textInputOutlinedDenseStyle);
        argsTil.setHint(context.getString(R.string.sh_args_hint));
        LinearLayout.LayoutParams tilLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tilLp.topMargin = (int) (10 * d);
        argsTil.setLayoutParams(tilLp);
        TextInputEditText argsEdit = new TextInputEditText(argsTil.getContext());
        argsEdit.setSingleLine(true);
        argsEdit.setTypeface(Typeface.MONOSPACE);
        argsEdit.setTextSize(13f);
        argsEdit.setText(TerminalPrefs.getLastScriptArgs(context, scriptKeyPath));
        argsTil.addView(argsEdit);
        root.addView(argsTil);

        // 6. Custom Env Vars Input
        TextInputLayout envTil = new TextInputLayout(dc, null,
                com.google.android.material.R.attr.textInputOutlinedDenseStyle);
        envTil.setHint(context.getString(R.string.sh_env_hint));
        LinearLayout.LayoutParams envLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        envLp.topMargin = (int) (8 * d);
        envTil.setLayoutParams(envLp);
        TextInputEditText envEdit = new TextInputEditText(envTil.getContext());
        envEdit.setMinLines(1);
        envEdit.setMaxLines(3);
        envEdit.setTypeface(Typeface.MONOSPACE);
        envEdit.setTextSize(12.5f);
        envEdit.setText(TerminalPrefs.getLastScriptEnv(context, scriptKeyPath));
        envTil.addView(envEdit);
        root.addView(envTil);

        // 7. Options checkboxes
        MaterialCheckBox keepShellBox = new MaterialCheckBox(dc);
        keepShellBox.setText(R.string.sh_keep_shell_after);
        keepShellBox.setChecked(TerminalPrefs.getLastScriptKeepShell(context, scriptKeyPath));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = (int) (6 * d);
        keepShellBox.setLayoutParams(cbLp);
        root.addView(keepShellBox);

        TextView warning = new TextView(dc);
        warning.setText(R.string.sh_warning);
        warning.setTextSize(11.5f);
        warning.setTextColor(muted);
        warning.setPadding(0, (int) (6 * d), 0, 0);
        AppFont.applyTo(warning);
        root.addView(warning);

        final boolean finalRootAvailable = rootAvailable;
        final boolean finalShizukuReady = shizukuReady;

        builder.setTitle(resolvedName)
                .setView(scroll)
                .setPositiveButton(R.string.sh_execute, (dialog, which) -> {
                    String selectedMode = modeKeys.get(Math.max(0, modeSpinner.getSelectedItemPosition()));
                    String selectedInterp = interpKeys[Math.max(0, interpSpinner.getSelectedItemPosition())];
                    String args = argsEdit.getText() != null ? argsEdit.getText().toString().trim() : "";
                    String envStr = envEdit.getText() != null ? envEdit.getText().toString().trim() : "";
                    boolean keepShell = keepShellBox.isChecked();

                    TerminalPrefs.saveScriptLaunchConfig(context, scriptKeyPath,
                            args, envStr, selectedMode, selectedInterp, keepShell);

                    launchInTerminal(context, readable, original, resolvedName,
                            selectedMode, selectedInterp, args, envStr, keepShell,
                            finalRootAvailable, finalShizukuReady);
                })
                .setNeutralButton(R.string.command_shell, (dialog, which) -> {
                    String selectedMode = modeKeys.get(Math.max(0, modeSpinner.getSelectedItemPosition()));
                    String args = argsEdit.getText() != null ? argsEdit.getText().toString().trim() : "";
                    String envStr = envEdit.getText() != null ? envEdit.getText().toString().trim() : "";
                    boolean asRoot = TerminalPrefs.MODE_ROOT.equals(selectedMode)
                            || (TerminalPrefs.MODE_AUTO.equals(selectedMode) && finalRootAvailable
                            && (PrivilegeManager.Root.isRootMode(context) || (original != null && !original.canRead())));

                    Intent intent = new Intent(context, CommandShellActivity.class);
                    File target = (original != null && (asRoot || original.canRead())) ? original : readable;
                    intent.putExtra("script_path", target.getAbsolutePath());
                    if (original != null && original.getParent() != null) {
                        intent.putExtra("working_dir", original.getParent());
                    }
                    intent.putExtra("run_as_root", asRoot);
                    if (!args.isEmpty()) intent.putExtra("script_args", args);
                    if (!envStr.isEmpty()) intent.putExtra("script_env", envStr);
                    context.startActivity(intent);
                });

        if (editCallback != null) {
            builder.setNegativeButton(R.string.edit, (dialog, which) ->
                    editCallback.onEditScript(readable, original));
        } else {
            builder.setNegativeButton(android.R.string.cancel, null);
        }

        AlertDialog dialog = DialogUtil.showHorizontal(builder);
        if (dialog != null && dialog.getWindow() != null) {
            dialog.getWindow().setGravity(Gravity.CENTER);
        }
    }

    private static void launchInTerminal(Context context, File readable, @Nullable File original,
                                         String fileName, String mode, String interpreter,
                                         String args, String envStr, boolean keepShell,
                                         boolean rootAvailable, boolean shizukuReady) {
        String resolvedMode = mode;
        if (TerminalPrefs.MODE_AUTO.equals(resolvedMode)) {
            if (rootAvailable && PrivilegeManager.Root.isRootMode(context)) {
                resolvedMode = TerminalPrefs.MODE_ROOT;
            } else if (shizukuReady && PrivilegeManager.Root.isShizukuMode(context)) {
                resolvedMode = TerminalPrefs.MODE_SHIZUKU;
            } else if (original != null && !original.canRead() && rootAvailable) {
                resolvedMode = TerminalPrefs.MODE_ROOT;
            } else if (original != null && !original.canRead() && shizukuReady) {
                resolvedMode = TerminalPrefs.MODE_SHIZUKU;
            } else {
                resolvedMode = TerminalPrefs.MODE_STANDARD;
            }
        }

        boolean asRoot = TerminalPrefs.MODE_ROOT.equals(resolvedMode);
        if (asRoot && !rootAvailable) {
            if (context instanceof android.app.Activity) {
                MpFeedback.show((android.app.Activity) context, context.getString(R.string.sh_root_unavailable), null);
            } else {
                android.widget.Toast.makeText(context, R.string.sh_root_unavailable, android.widget.Toast.LENGTH_SHORT).show();
            }
            return;
        }

        boolean isPrivileged = asRoot || TerminalPrefs.MODE_SHIZUKU.equals(resolvedMode);
        File targetScript = original;
        if (targetScript == null || (!isPrivileged && !targetScript.canRead())) {
            targetScript = readable;
        }

        String workingDir = null;
        if (original != null && original.getParentFile() != null) {
            workingDir = original.getParent();
        } else if (readable.getParentFile() != null) {
            workingDir = readable.getParent();
        }

        Intent intent = new Intent(context, TerminalActivity.class);
        intent.putExtra(TerminalActivity.EXTRA_SCRIPT_PATH, targetScript.getAbsolutePath());
        intent.putExtra(TerminalActivity.EXTRA_SCRIPT_NAME, fileName);
        if (workingDir != null) {
            intent.putExtra(TerminalActivity.EXTRA_WORKING_DIR, workingDir);
        }
        intent.putExtra(TerminalActivity.EXTRA_RUN_AS_ROOT, asRoot);
        intent.putExtra(TerminalActivity.EXTRA_EXEC_MODE, resolvedMode);
        intent.putExtra(TerminalActivity.EXTRA_INTERPRETER, interpreter);
        if (!TextUtils.isEmpty(args)) {
            intent.putExtra(TerminalActivity.EXTRA_SCRIPT_ARGS, args);
        }
        if (!TextUtils.isEmpty(envStr)) {
            intent.putExtra(TerminalActivity.EXTRA_SCRIPT_ENV, envStr);
        }
        intent.putExtra(TerminalActivity.EXTRA_KEEP_SHELL, keepShell);
        context.startActivity(intent);
    }

    private static TextView makeSectionLabel(Context dc, String text, int color, float density) {
        TextView tv = new TextView(dc);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.setTextColor(color);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, (int) (10 * density), 0, (int) (2 * density));
        AppFont.applyTo(tv);
        return tv;
    }

    @NonNull
    private static ScriptInspection inspectScript(@Nullable File file) {
        ScriptInspection out = new ScriptInspection();
        if (file == null || !file.isFile() || !file.canRead()) return out;
        out.sizeBytes = file.length();
        byte[] head = new byte[(int) Math.min(file.length(), 16384)];
        int read = 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            read = fis.read(head);
        } catch (Throwable ignored) {}
        if (read <= 0) return out;
        if (read >= 4 && head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F') {
            out.isElf = true;
            return out;
        }
        if (read >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
            out.hasBom = true;
        }
        for (int i = 0; i < read; i++) {
            if (head[i] == '\r') {
                out.hasCrlf = true;
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            int count = 0;
            while ((line = br.readLine()) != null) {
                count++;
                if (count == 1) {
                    if (line.startsWith("\uFEFF")) line = line.substring(1);
                    if (line.startsWith("#!")) {
                        out.shebang = line.trim();
                    }
                }
                if (count <= 12) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line.length() > 120 ? line.substring(0, 120) + "..." : line);
                }
            }
            out.lineCount = count;
            if (count > 12) {
                sb.append("\n... (+").append(count - 12).append(" lines)");
            }
        } catch (Throwable ignored) {}
        out.preview = sb.toString();
        return out;
    }
}
