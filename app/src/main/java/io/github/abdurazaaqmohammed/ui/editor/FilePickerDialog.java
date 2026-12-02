package io.github.abdurazaaqmohammed.ui.editor;

import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;







import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Environment;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import io.github.abdurazaaqmohammed.domain.files.FileSorting;
import io.github.abdurazaaqmohammed.ui.main.SortDirectionToggle;

import org.apache.commons.io.FilenameUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.codehasan.colorpicker.extensions.Extensions;
import modder.hub.dexeditor.views.FastScrollerRecyclerView;

public class FilePickerDialog {

    public static final int SINGLE_MODE = 0;
    public static final int MULTI_MODE = 1;

    public static final int FILE_SELECT = 0;
    public static final int DIR_SELECT = 1;
    public static final int FILE_AND_DIR_SELECT = 2;

    private static final String PREF_SORT = "custom_picker_sort";
    private static final String PREF_REVERSE = "custom_picker_reverse";
    private static final String PREF_FILTER = "custom_picker_filter";
    private static final String PREF_LAST_PATH = "custom_picker_last_path";

    public interface OnFileSelectedListener {
        void onFileSelected(String[] files);
    }

    public static class Properties {
        public int selection_mode = SINGLE_MODE;
        public int selection_type = FILE_SELECT;
        public File root;
        public File offset;
        public String[] extensions;
        public String preferenceKey;
        public boolean restoreLastPath = true;
    }

    private final Context context;
    private final Properties props;
    private SharedPreferences settings;
    private OnFileSelectedListener listener;
    private String title;
    private AppCompatDialog dialog;
    private TextView pathView;
    private TextView selectionInfoView;
    private MaterialButton selectButton;
    private PickerIconLoader iconLoader;
    private PickerAdapter adapter;
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final List<File> entries = new ArrayList<>();
    private File currentDir;
    private String nameFilter = "";
    private Runnable cancelListener;
    private boolean delivered;

    public FilePickerDialog(Context context, Properties properties) {
        this.context = context;
        this.props = properties;
    }

    public void setDialogSelectionListener(OnFileSelectedListener listener) {
        this.listener = listener;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    /**
     * Called when the dialog goes away without a selection, so a host that is
     * only a picker entry point (the SAF activity) can close itself too.
     */
    public void setOnCancelListener(Runnable listener) {
        this.cancelListener = listener;
    }

    public void show() {
        settings = PreferenceManager.getDefaultSharedPreferences(context);
        iconLoader = new PickerIconLoader(context);
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_file_picker, null);
        View rootView = view.findViewById(R.id.file_picker_root);
        TextView titleView = view.findViewById(R.id.file_picker_title);
        if (titleView != null) {
            titleView.setText(title != null ? title : context.getString(R.string.select));
        }
        ImageButton closeButton = view.findViewById(R.id.file_picker_close);
        pathView = view.findViewById(R.id.file_picker_path);
        ImageButton sortButton = view.findViewById(R.id.file_picker_sort);
        selectionInfoView = view.findViewById(R.id.file_picker_selection_info);
        MaterialButton cancelButton = view.findViewById(R.id.file_picker_cancel);
        selectButton = view.findViewById(R.id.file_picker_select);
        EditText searchView = view.findViewById(R.id.file_picker_search);
        searchView.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                nameFilter = s.toString().toLowerCase(Locale.ROOT);
                reloadCurrent();
            }
        });
        FastScrollerRecyclerView recyclerView = view.findViewById(R.id.file_picker_list);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setAdapter(adapter = new PickerAdapter());

        currentDir = resolveStartDir();

        sortButton.setOnClickListener(v -> showSortDialog());
        try {
            ImageButton refreshButton = view.findViewById(R.id.file_picker_refresh);
            if (refreshButton != null) refreshButton.setOnClickListener(v -> refresh());
        } catch (Exception ignored) { }
        pathView.setOnClickListener(v -> {
            View textInputLayout = LayoutInflater.from(context).inflate(R.layout.material_edittext, null);
            EditText input = textInputLayout.findViewById(R.id.m_et_edittext);
            input.setText(((TextView) v).getText());
            AlertDialog ad = new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.path)
                    .setView(textInputLayout)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(android.R.string.paste, null) // Note: Need to set it after otherwise the dialog auto close
                    .setPositiveButton(android.R.string.ok, null).show();
            ad.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v1 -> {
                File inputPath = new File(input.getText().toString());
                if (isAccessibleDirectory(inputPath)) {
                    loadDirectory(inputPath);
                    ad.dismiss();
                } else {
                    Extensions.showMessage(ad, "Failed to navigate to " + inputPath);
                }
            });
            ad.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v2 -> {
                int selectionStart = input.getSelectionStart();
                int selectionEnd = input.getSelectionEnd();
                if (selectionStart != selectionEnd) {
                    input.getText().delete(selectionStart, selectionEnd);
                }
                CharSequence text = ((ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE)).getText();
                if (TextUtils.isEmpty(text)) Extensions.showMessage(ad, context.getString(R.string.nothing_found_to_paste));
                else input.getText().insert(selectionStart, text);
            });
        });

        dialog = new AppCompatDialog(context, 0);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(view);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);

        if (closeButton != null) closeButton.setOnClickListener(v -> dialog.cancel());
        if (cancelButton != null) cancelButton.setOnClickListener(v -> dialog.cancel());
        if (selectButton != null) {
            if (props.selection_mode == MULTI_MODE) {
                selectButton.setVisibility(View.VISIBLE);
                selectButton.setOnClickListener(v -> returnSelection());
            } else if (props.selection_type == DIR_SELECT || props.selection_type == FILE_AND_DIR_SELECT) {
                selectButton.setVisibility(View.VISIBLE);
                selectButton.setOnClickListener(v -> selectAndReturn(new String[]{currentDir.getAbsolutePath()}));
            } else {
                selectButton.setVisibility(View.GONE);
            }
        }
        updateSelectionUi();

        final int surfaceColor = resolveSurfaceColor();
        if (rootView != null) {
            rootView.setBackgroundColor(surfaceColor);
            ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
                Insets bars = insets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                                | WindowInsetsCompat.Type.displayCutout()
                                | WindowInsetsCompat.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        applyFullscreenWindow(dialog.getWindow(), surfaceColor);

        dialog.setOnDismissListener(d -> {
            if (!delivered && cancelListener != null) cancelListener.run();
        });
        loadDirectory(currentDir);
        // Refresh when the dialog window regains focus (files may have changed while open).
        try {
            dialog.setOnShowListener(d -> {
                try {
                    Window w = dialog.getWindow();
                    applyFullscreenWindow(w, surfaceColor);
                    if (rootView != null) ViewCompat.requestApplyInsets(rootView);
                    if (w != null && w.getDecorView() != null) vFocusHelper(w.getDecorView());
                } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
        sortButton.setOnLongClickListener(v -> { refresh(); return true; });
        dialog.show();
    }

    private int resolveSurfaceColor() {
        TypedValue tv = new TypedValue();
        if (context.getTheme().resolveAttribute(com.google.android.material.R.attr.colorSurface, tv, true)) {
            if (tv.resourceId != 0) {
                return context.getColor(tv.resourceId);
            }
            return tv.data;
        }
        return Color.WHITE;
    }

    private void applyFullscreenWindow(Window w, int surfaceColor) {
        if (w == null) return;
        w.setBackgroundDrawable(new ColorDrawable(surfaceColor));
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setGravity(Gravity.FILL);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(surfaceColor);
        w.setNavigationBarColor(surfaceColor);
        boolean isLight = ColorUtils.calculateLuminance(surfaceColor) > 0.5;
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(w, w.getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(isLight);
            controller.setAppearanceLightNavigationBars(isLight);
        }
    }

    private void updateSelectionUi() {
        if (props.selection_mode == MULTI_MODE) {
            int count = selectedPaths.size();
            if (selectionInfoView != null) {
                selectionInfoView.setText(count > 0 ? String.valueOf(count) : "");
            }
            if (selectButton != null) {
                String base = context.getString(R.string.select);
                selectButton.setText(count > 0 ? base + " (" + count + ")" : base);
            }
        } else if (selectionInfoView != null) {
            selectionInfoView.setText("");
        }
    }

    private void vFocusHelper(View decor) {
        try {
            decor.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) refresh();
            });
        } catch (Exception ignored) { }
    }

    private File resolveStartDir() {
        String saved = props.restoreLastPath ? settings.getString(prefLastPath(), null) : null;
        if (saved != null) {
            File savedDir = new File(saved);
            if (isAccessibleDirectory(savedDir)) return savedDir;
        }
        if (props.offset != null && isAccessibleDirectory(props.offset)) return props.offset;
        if (props.root != null && isAccessibleDirectory(props.root)) return props.root;
        return Environment.getExternalStorageDirectory();
    }

    private boolean isAccessibleDirectory(File directory) {
        if (directory.isDirectory() && directory.canRead()) return true;
        return PrivilegeManager.Files.fileOpsConfigured(context)
                && PrivilegeManager.Files.fileOpsOn(context)
                && PrivilegeManager.Files.isDirectory(context, directory.getAbsolutePath());
    }

    public String getCurrentDirectory() {
        return currentDir == null ? null : currentDir.getAbsolutePath();
    }

    private String prefLastPath() {
        return props.preferenceKey == null ? PREF_LAST_PATH : PREF_LAST_PATH + '_' + props.preferenceKey;
    }

    private void loadDirectory(File dir) {
        currentDir = dir;
        entries.clear();
        File[] files = dir.listFiles();
        boolean needsStat = files == null || files.length == 0;
        if (files != null) {
            for (File entry : files) {
                if (!entry.isDirectory() && !entry.isFile()) needsStat = true;
            }
        }
        if (needsStat && PrivilegeManager.Files.fileOpsConfigured(context)
                && PrivilegeManager.Files.fileOpsOn(context)) {
            // Android/data, /data and friends cannot be listed by this uid;
            // borrow the root/Shizuku backend so the picker browses exactly the
            // folders the file manager does.
            try {
                File[] elevated = PrivilegeManager.Files.listWithStat(context, dir.getAbsolutePath());
                if (elevated != null) files = elevated;
            } catch (Exception ignored) {
            }
        }
        if (files != null) {
            List<File> list = new ArrayList<>();
            for (File f : files) {
                if (f == null) continue;
                if (f.isFile() && !passesExtension(f)) continue;
                if (!matchesFilter(f)) continue;
                if (!nameFilter.isEmpty() && !f.getName().toLowerCase(Locale.ROOT).contains(nameFilter)) continue;
                list.add(f);
            }
            sortFiles(list);
            entries.addAll(list);
        }
        adapter.notifyDataSetChanged();
        pathView.setText(dir.getAbsolutePath());
        settings.edit().putString(prefLastPath(), dir.getAbsolutePath()).apply();
    }

    private boolean passesExtension(File f) {
        if (props.extensions == null || props.extensions.length == 0) return true;
        String ext = FilenameUtils.getExtension(f.getName()).toLowerCase(Locale.ROOT);
        for (String allowed : props.extensions) {
            String a = allowed.toLowerCase(Locale.ROOT);
            if (a.startsWith(".")) a = a.substring(1);
            if (ext.equals(a)) return true;
        }
        return false;
    }

    private boolean matchesFilter(File f) {
        int filter = settings.getInt(PREF_FILTER, 0); // 0 all, 1 files, 2 folders
        if (filter == 0) return true;
        return (filter == 1) ? f.isFile() : f.isDirectory();
    }

    private void sortFiles(List<File> list) {
        int sortBy = settings.getInt(PREF_SORT, 0); // 0 name, 1 size, 2 date, 3 type
        boolean reverse = settings.getBoolean(PREF_REVERSE, false);
        list.sort((f1, f2) -> {
            int result;
            switch (sortBy) {
                case 1:
                    result = Long.compare(f1.length(), f2.length());
                    break;
                case 2:
                    result = Long.compare(f1.lastModified(), f2.lastModified());
                    break;
                case 3:
                    result = extOf(f1).compareToIgnoreCase(extOf(f2));
                    if (result == 0) result = FileSorting.compareNaturalIgnoreCase(f1.getName(), f2.getName());
                    break;
                default:
                    result = FileSorting.compareNaturalIgnoreCase(f1.getName(), f2.getName());
                    break;
            }
            if (f1.isDirectory() && !f2.isDirectory()) return -1;
            if (!f1.isDirectory() && f2.isDirectory()) return 1;
            return reverse ? -result : result;
        });
    }

    private static String extOf(File f) {
        return FilenameUtils.getExtension(f.getName());
    }

    private void showSortDialog() {
        int sortBy = settings.getInt(PREF_SORT, 0);
        boolean reverse = settings.getBoolean(PREF_REVERSE, false);
        String[] options = {
                context.getString(R.string.sort_name),
                context.getString(R.string.sort_size),
                context.getString(R.string.sort_date),
                "Type"
        };
        RadioGroup group = new RadioGroup(context);
        group.setPadding(32, 16, 32, 16);
        for (int i = 0; i < options.length; i++) {
            RadioButton rb = new RadioButton(context);
            rb.setText(options[i]);
            rb.setId(i);
            if (i == sortBy) rb.setChecked(true);
            group.addView(rb);
        }
        SortDirectionToggle directionToggle = new SortDirectionToggle(context);
        directionToggle.setDescending(reverse);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(group);
        content.addView(directionToggle);
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.sort_by)
                .setView(content)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    settings.edit()
                            .putInt(PREF_SORT, group.getCheckedRadioButtonId())
                            .putBoolean(PREF_REVERSE, directionToggle.isDescending())
                            .apply();
                    reloadCurrent();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void reloadCurrent() {
        loadDirectory(currentDir);
    }

    public void dismiss() {
        cancelListener = null;
        if (dialog != null) dialog.dismiss();
    }

    public void refresh() {
        try {
            if (currentDir != null) loadDirectory(currentDir);
        } catch (Exception ignored) { }
    }

    private void handleClick(File f) {
        if (f.isDirectory()) {
            loadDirectory(f);
        } else {
            if (props.selection_mode == MULTI_MODE) toggleSelection(f);
            else selectAndReturn(new String[]{f.getAbsolutePath()});
        }
    }

    private boolean handleLongClick(File f) {
        if (props.selection_mode == MULTI_MODE) {
            toggleSelection(f);
            return true;
        }
        if (f.isDirectory() && props.selection_mode == SINGLE_MODE
                && (props.selection_type == DIR_SELECT || props.selection_type == FILE_AND_DIR_SELECT)) {
            selectAndReturn(new String[]{f.getAbsolutePath()});
            return true;
        }
        return false;
    }

    private void toggleSelection(File f) {
        String path = f.getAbsolutePath();
        if (!selectedPaths.add(path)) selectedPaths.remove(path);
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void selectAndReturn(String[] paths) {
        delivered = true;
        if (listener != null) listener.onFileSelected(paths);
        dialog.dismiss();
    }

    private void returnSelection() {
        if (selectedPaths.isEmpty()) {
            if(context instanceof Activity a) Extensions.showMessage(a, R.string.select_none);
            else Toast.makeText(context, R.string.select_none, Toast.LENGTH_SHORT).show();
            return;
        }
        delivered = true;
        if (listener != null) listener.onFileSelected(selectedPaths.toArray(new String[0]));
        dialog.dismiss();
    }

    private class PickerAdapter extends RecyclerView.Adapter<PickerAdapter.ViewHolder> {

        @Override
        public int getItemCount() {
            return entries.size() + 1;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new ViewHolder(LayoutInflater.from(context).inflate(R.layout.dialog_file_picker_item, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            if (position == 0) {
                holder.fileNameView.setText("..");
                iconLoader.setupUpView(holder.fileIconView, holder.fileDateView);
                holder.itemView.setBackgroundColor(Color.TRANSPARENT);
                if (holder.selectIndicatorView != null) holder.selectIndicatorView.setVisibility(View.GONE);
                holder.itemView.setOnClickListener(v -> {
                    File parent = currentDir.getParentFile();
                    if (parent != null) loadDirectory(parent);
                });
                return;
            }
            File f = entries.get(position - 1);
            iconLoader.setupFileView(f, holder.fileIconView, holder.fileDateView);
            holder.fileNameView.setText(f.getName());
            boolean selected = selectedPaths.contains(f.getAbsolutePath());
            holder.itemView.setBackgroundColor(selected ? 0x223399FF : Color.TRANSPARENT);
            if (holder.selectIndicatorView != null) {
                if (props.selection_mode == MULTI_MODE) {
                    holder.selectIndicatorView.setVisibility(View.VISIBLE);
                    holder.selectIndicatorView.setImageResource(selected ? R.drawable.baseline_check_circle_24 : R.drawable.ic_circle_outline_24);
                    holder.selectIndicatorView.setColorFilter(selected ? 0xFF3399FF : 0xFF888888);
                    holder.selectIndicatorView.setOnClickListener(v -> toggleSelection(f));
                } else {
                    holder.selectIndicatorView.setVisibility(View.GONE);
                }
            }
            holder.itemView.setOnClickListener(v -> handleClick(f));
            holder.itemView.setOnLongClickListener(v -> handleLongClick(f));
        }

        static class ViewHolder extends RecyclerView.ViewHolder {
            final TextView fileNameView, fileDateView;
            final ImageView fileIconView;
            final ImageView selectIndicatorView;

            ViewHolder(View v) {
                super(v);
                fileNameView = v.findViewById(R.id.fileName);
                fileIconView = v.findViewById(R.id.fileIcon);
                fileDateView = v.findViewById(R.id.fileDate);
                selectIndicatorView = v.findViewById(R.id.selectIndicator);
            }
        }
    }
}