package io.github.abdurazaaqmohammed.ui.editor;

import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;







import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import io.github.abdurazaaqmohammed.data.prefs.BookmarkStore;
import io.github.abdurazaaqmohammed.domain.files.FileSorting;
import io.github.abdurazaaqmohammed.ui.main.SortDirectionToggle;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

import org.apache.commons.io.FilenameUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.AppFont;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.common.util.KeyboardUtil;
import io.github.abdurazaaqmohammed.ui.common.views.FileNameTextView;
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
        public boolean allowFileNameInput = false;
        public String defaultFileName;
        public String fileNameHint;
        public String requiredExtension;
    }

    private final Context context;
    private final Properties props;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger loadGeneration = new AtomicInteger(0);
    private SharedPreferences settings;
    private OnFileSelectedListener listener;
    private String title;
    private AppCompatDialog dialog;
    private TextView pathView;
    private TextView selectionInfoView;
    private MaterialButton selectButton;
    private BottomSheetDialog bookmarksSheet;
    private TextInputLayout fileNameLayout;
    private TextInputEditText fileNameInput;
    private PickerIconLoader iconLoader;
    private PickerAdapter adapter;
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final List<File> entries = new ArrayList<>();
    private File currentDir;
    private File loadedDir;
    private File[] loadedRawFiles;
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
        fileNameLayout = view.findViewById(R.id.file_picker_filename_layout);
        fileNameInput = view.findViewById(R.id.file_picker_filename);
        ImageButton sortButton = view.findViewById(R.id.file_picker_sort);
        selectionInfoView = view.findViewById(R.id.file_picker_selection_info);
        MaterialButton cancelButton = view.findViewById(R.id.file_picker_cancel);
        selectButton = view.findViewById(R.id.file_picker_select);
        EditText searchView = view.findViewById(R.id.file_picker_search);
        AppFont.applyTo(pathView);
        AppFont.applyTo(searchView);
        if (props.allowFileNameInput && fileNameLayout != null && fileNameInput != null) {
            fileNameLayout.setVisibility(View.VISIBLE);
            AppFont.applyTo(fileNameInput);
            if (!TextUtils.isEmpty(props.fileNameHint)) fileNameLayout.setHint(props.fileNameHint);
            if (!TextUtils.isEmpty(props.defaultFileName)) {
                fileNameInput.setText(props.defaultFileName);
                int dot = props.defaultFileName.lastIndexOf('.');
                if (dot > 0) fileNameInput.setSelection(0, dot);
                else fileNameInput.setSelection(props.defaultFileName.length());
            }
            fileNameInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    if (fileNameLayout.getError() != null) fileNameLayout.setError(null);
                }
            });
        }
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
            MaterialAlertDialogBuilder pathBuilder = BaseDialog.builder(context);
            View textInputLayout = LayoutInflater.from(pathBuilder.getContext())
                    .inflate(R.layout.material_edittext, null);
            EditText input = textInputLayout.findViewById(R.id.m_et_edittext);
            AppFont.applyTo(input);
            input.setText(((TextView) v).getText());
            AlertDialog ad = DialogUtil.showHorizontal(pathBuilder
                    .setTitle(R.string.path)
                    .setView(textInputLayout)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(android.R.string.paste, null) // Note: Need to set it after otherwise the dialog auto close
                    .setPositiveButton(android.R.string.ok, null));
            applyChrome(ad);
            ad.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v1 -> {
                File inputPath = new File(input.getText().toString());
                if (isAccessibleDirectory(inputPath)) {
                    loadDirectory(inputPath);
                    ad.dismiss();
                } else {
                    feedback("Failed to navigate to " + inputPath);
                }
            });
            ad.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v2 -> {
                int selectionStart = input.getSelectionStart();
                int selectionEnd = input.getSelectionEnd();
                if (selectionStart != selectionEnd) {
                    input.getText().delete(selectionStart, selectionEnd);
                }
                CharSequence text = ((ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE)).getText();
                if (TextUtils.isEmpty(text)) feedback(R.string.nothing_found_to_paste);
                else input.getText().insert(selectionStart, text);
            });
        });

        final View bottomBar = view.findViewById(R.id.file_picker_bottom_bar);
        dialog = new AppCompatDialog(context, 0) {
            private boolean bottomSwipeTracking;
            private boolean bottomSwipeTriggered;
            private float downX;
            private float downY;

            @Override
            public boolean dispatchTouchEvent(@NonNull MotionEvent ev) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    bottomSwipeTracking = false;
                    bottomSwipeTriggered = false;
                    float rawY = ev.getRawY();
                    boolean inBottomZone = false;
                    if (bottomBar != null && bottomBar.getVisibility() == View.VISIBLE) {
                        Rect rect = new Rect();
                        if (bottomBar.getGlobalVisibleRect(rect) && rawY >= rect.top) {
                            inBottomZone = true;
                        }
                    }
                    if (!inBottomZone) {
                        Window w = getWindow();
                        View decor = w == null ? null : w.getDecorView();
                        if (decor != null) {
                            int[] loc = new int[2];
                            decor.getLocationOnScreen(loc);
                            float bottomEdge = loc[1] + decor.getHeight();
                            float edgeHeight = 56f * context.getResources().getDisplayMetrics().density;
                            if (rawY >= bottomEdge - edgeHeight) {
                                inBottomZone = true;
                            }
                        }
                    }
                    if (inBottomZone) {
                        bottomSwipeTracking = true;
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                    }
                } else if (action == MotionEvent.ACTION_MOVE && bottomSwipeTracking && !bottomSwipeTriggered) {
                    float dyUp = downY - ev.getRawY();
                    float dx = Math.abs(ev.getRawX() - downX);
                    float threshold = 32f * context.getResources().getDisplayMetrics().density;
                    if (dyUp >= threshold && dyUp > dx * 1.2f) {
                        bottomSwipeTriggered = true;
                        bottomSwipeTracking = false;
                        MotionEvent cancel = MotionEvent.obtain(ev);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                        showBookmarksSheet();
                        return true;
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (bottomSwipeTriggered) {
                        bottomSwipeTriggered = false;
                        bottomSwipeTracking = false;
                        return true;
                    }
                    bottomSwipeTracking = false;
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(view);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);

        if (closeButton != null) closeButton.setOnClickListener(v -> dialog.cancel());
        if (cancelButton != null) cancelButton.setOnClickListener(v -> dialog.cancel());
        if (selectButton != null) {
            if (props.allowFileNameInput) {
                selectButton.setVisibility(View.VISIBLE);
                selectButton.setText(R.string.save);
                selectButton.setOnClickListener(v -> confirmFileNameSave());
            } else if (props.selection_mode == MULTI_MODE) {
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

        KeyboardUtil.resizeForIme(dialog);
        dialog.setOnDismissListener(d -> {
            loadGeneration.incrementAndGet();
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

    private void showBookmarksSheet() {
        if (bookmarksSheet != null && bookmarksSheet.isShowing()) return;
        BookmarkStore store = new BookmarkStore(context);
        Map<String, String> labels = store.loadLabels();
        Map<String, String> unique = new LinkedHashMap<>();
        for (File f : store.loadBookmarks()) {
            if (f != null && f.getPath() != null) {
                unique.putIfAbsent(f.getPath(), "");
            }
        }
        for (String group : store.loadGroups()) {
            for (File f : store.loadGroup(group)) {
                if (f != null && f.getPath() != null) {
                    unique.putIfAbsent(f.getPath(), group);
                }
            }
        }
        if (unique.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.bookmarks) + ": 0", Toast.LENGTH_SHORT).show();
            return;
        }

        final List<File> targets = new ArrayList<>(unique.size());
        final List<String> titles = new ArrayList<>(unique.size());
        final List<String> subtitles = new ArrayList<>(unique.size());
        for (Map.Entry<String, String> entry : unique.entrySet()) {
            File f = new File(entry.getKey());
            targets.add(f);
            String customLabel = labels.get(entry.getKey());
            String name = !TextUtils.isEmpty(customLabel) ? customLabel
                    : (!TextUtils.isEmpty(f.getName()) ? f.getName() : entry.getKey());
            titles.add(name);
            String group = entry.getValue();
            subtitles.add(TextUtils.isEmpty(group) ? entry.getKey() : "[" + group + "] " + entry.getKey());
        }

        float density = context.getResources().getDisplayMetrics().density;
        int padH = Math.round(16 * density);
        int padV = Math.round(12 * density);

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);

        TextView header = new TextView(context);
        header.setText(R.string.bookmarks);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        header.setTypeface(null, android.graphics.Typeface.BOLD);
        header.setPadding(padH, padV, padH, padV);
        container.addView(header);

        ListView listView = new ListView(context);
        listView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(320 * density)));
        listView.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_list_item_2, android.R.id.text1, titles) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View row = super.getView(position, convertView, parent);
                TextView t1 = row.findViewById(android.R.id.text1);
                TextView t2 = row.findViewById(android.R.id.text2);
                if (t1 != null) {
                    t1.setText(titles.get(position));
                    t1.setSingleLine(true);
                    t1.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                }
                if (t2 != null) {
                    t2.setText(subtitles.get(position));
                    t2.setSingleLine(true);
                    t2.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                }
                return row;
            }
        });
        listView.setOnItemClickListener((parent, v, position, id) -> {
            File target = targets.get(position);
            File dest = target.isDirectory() ? target : (target.isFile() ? target.getParentFile() : target);
            if (dest != null && isAccessibleDirectory(dest)) {
                loadDirectory(dest);
                if (bookmarksSheet != null) bookmarksSheet.dismiss();
            } else {
                Toast.makeText(context, "Failed to navigate to " + target.getPath(), Toast.LENGTH_SHORT).show();
            }
        });
        container.addView(listView);

        bookmarksSheet = io.github.abdurazaaqmohammed.ui.common.base.BaseDialog.bottomSheet(context);
        bookmarksSheet.setContentView(container);
        bookmarksSheet.setOnDismissListener(d -> bookmarksSheet = null);
        bookmarksSheet.show();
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
        return FilePickerSupport.resolveLastPathPreferenceKey(props.preferenceKey);
    }

    private void confirmFileNameSave() {
        String raw = fileNameInput != null && fileNameInput.getText() != null
                ? fileNameInput.getText().toString() : "";
        String normalized = FilePickerSupport.normalizeSaveFileName(raw, props.requiredExtension);
        if (normalized == null) {
            if (fileNameLayout != null) fileNameLayout.setError(context.getString(R.string.invalid_filename));
            return;
        }
        if (fileNameLayout != null) fileNameLayout.setError(null);
        File targetDir = currentDir != null ? currentDir : resolveStartDir();
        selectAndReturn(new String[]{new File(targetDir, normalized).getAbsolutePath()});
    }

    private void loadDirectory(File dir) {
        if (dir == null) return;
        final boolean dirChanged = !dir.equals(loadedDir);
        currentDir = dir;
        pathView.setText(dir.getAbsolutePath());
        if (props.restoreLastPath) {
            settings.edit().putString(prefLastPath(), dir.getAbsolutePath()).apply();
        }
        if (!dirChanged && loadedRawFiles != null) {
            bindRawFiles(loadedRawFiles);
            return;
        }
        entries.clear();
        adapter.notifyDataSetChanged();
        final int seq = loadGeneration.incrementAndGet();
        AppExecutors.io().execute(() -> {
            File[] raw = fetchRawDirectoryEntries(dir);
            mainHandler.post(() -> {
                if (seq != loadGeneration.get() || !dir.equals(currentDir)) return;
                if (context instanceof Activity a && (a.isFinishing() || a.isDestroyed())) return;
                loadedDir = dir;
                loadedRawFiles = raw;
                bindRawFiles(raw);
            });
        });
    }

    @Nullable
    private File[] fetchRawDirectoryEntries(File dir) {
        File[] files = dir.listFiles();
        boolean needsStat = files == null || files.length == 0;
        if (files != null) {
            for (File entry : files) {
                if (!entry.isDirectory() && !entry.isFile()) {
                    needsStat = true;
                    break;
                }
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
        return files;
    }

    private void bindRawFiles(@Nullable File[] files) {
        entries.clear();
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
        MaterialAlertDialogBuilder builder = BaseDialog.builder(context);
        Context dialogContext = builder.getContext();
        RadioGroup group = new RadioGroup(dialogContext);
        group.setPadding(dp(dialogContext, 16), dp(dialogContext, 8),
                dp(dialogContext, 16), dp(dialogContext, 8));
        for (int i = 0; i < options.length; i++) {
            RadioButton rb = new RadioButton(dialogContext);
            rb.setText(options[i]);
            rb.setId(i);
            rb.setMinimumHeight(dp(dialogContext, 48));
            AppFont.applyTo(rb);
            if (i == sortBy) rb.setChecked(true);
            group.addView(rb);
        }
        SortDirectionToggle directionToggle = new SortDirectionToggle(dialogContext);
        directionToggle.setDescending(reverse);
        applyAppFontToTexts(directionToggle);
        LinearLayout content = new LinearLayout(dialogContext);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(group);
        content.addView(directionToggle);
        AlertDialog sortDialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.sort_by)
                .setView(boundedScroll(dialogContext, content))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    settings.edit()
                            .putInt(PREF_SORT, group.getCheckedRadioButtonId())
                            .putBoolean(PREF_REVERSE, directionToggle.isDescending())
                            .apply();
                    reloadCurrent();
                })
                .setNegativeButton(android.R.string.cancel, null));
        applyChrome(sortDialog);
    }

    private void reloadCurrent() {
        loadDirectory(currentDir);
    }

    public void dismiss() {
        cancelListener = null;
        loadGeneration.incrementAndGet();
        try {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (Exception ignored) {
        }
    }

    public void refresh() {
        try {
            loadedDir = null;
            loadedRawFiles = null;
            if (currentDir != null) loadDirectory(currentDir);
        } catch (Exception ignored) { }
    }

    private void handleClick(File f) {
        if (f.isDirectory()) {
            loadDirectory(f);
        } else if (props.allowFileNameInput && fileNameInput != null) {
            String name = f.getName();
            fileNameInput.setText(name);
            fileNameInput.setSelection(name.length());
            if (fileNameLayout != null) fileNameLayout.setError(null);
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

    // The picker is not always hosted by an Activity (e.g. a stored context);
    // MpFeedback needs one, so non-Activity hosts keep the plain Toast shape.
    private void feedback(@androidx.annotation.StringRes int resId) {
        feedback(context.getString(resId));
    }

    private void feedback(CharSequence message) {
        if (context instanceof Activity activity) {
            MpFeedback.show(activity, message, null);
        } else {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        }
    }

    private void returnSelection() {
        if (selectedPaths.isEmpty()) {
            feedback(R.string.select_none);
            return;
        }
        delivered = true;
        if (listener != null) listener.onFileSelected(selectedPaths.toArray(new String[0]));
        dialog.dismiss();
    }

    // Inflated dialog title/message/buttons bypass the activity inflater's
    // app-font factory, so apply it explicitly. No-op without a custom font.
    private static void applyChrome(AlertDialog dialog) {
        if (dialog == null) return;
        AppFont.applyTo(dialog.findViewById(androidx.appcompat.R.id.alertTitle));
        AppFont.applyTo(dialog.findViewById(android.R.id.message));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_NEGATIVE));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_NEUTRAL));
    }

    private static void applyAppFontToTexts(View root) {
        if (root instanceof TextView text) AppFont.applyTo(text);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                applyAppFontToTexts(group.getChildAt(i));
            }
        }
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * Bounded-scroll precedent (48dp minimum viewport, 55% cap): AppCompat
     * replaces custom-view LayoutParams during attachment, so measurement
     * is bounded instead, respecting the space left by the title/actions.
     */
    private static NestedScrollView boundedScroll(Context context, View body) {
        NestedScrollView scroll = new NestedScrollView(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int cap55 = Math.round(getResources().getDisplayMetrics().heightPixels * 0.55f);
                int maxHeight = cap55;
                if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    int available = MeasureSpec.getSize(heightMeasureSpec);
                    View buttons = getRootView().findViewById(androidx.appcompat.R.id.buttonPanel);
                    if (buttons != null && buttons.getVisibility() != View.GONE) {
                        available -= Math.max(0, buttons.getMeasuredHeight() - minimumHeight(buttons));
                    }
                    maxHeight = Math.min(cap55, Math.max(0, available));
                }
                int minViewport = Math.min(dp(getContext(), 48), Math.max(1, cap55));
                maxHeight = Math.max(maxHeight, minViewport);
                super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            }
        };
        scroll.setFillViewport(false);
        scroll.addView(body, new NestedScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    // Match AlertDialogLayout's minimum-height lookup through a one-child panel.
    private static int minimumHeight(View view) {
        if (view.getMinimumHeight() > 0) return view.getMinimumHeight();
        if (view instanceof ViewGroup group && group.getChildCount() == 1) {
            return minimumHeight(group.getChildAt(0));
        }
        return 0;
    }

    private class PickerAdapter extends RecyclerView.Adapter<PickerAdapter.ViewHolder> {

        @Override
        public int getItemCount() {
            return entries.size() + 1;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ViewHolder holder = new ViewHolder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.dialog_file_picker_item, parent, false));
            AppFont.applyTo(holder.fileNameView);
            AppFont.applyTo(holder.fileDateView);
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            if (position == 0) {
                FileNameTextView.setFileName(holder.fileNameView, "..", true);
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
            FileNameTextView.setFileName(holder.fileNameView, f.getName(), f.isDirectory());
            boolean selected = selectedPaths.contains(f.getAbsolutePath());
            Context itemContext = holder.itemView.getContext();
            int primary = MaterialColors.getColor(itemContext,
                    com.google.android.material.R.attr.colorPrimary, 0xFF3399FF);
            holder.itemView.setBackgroundColor(selected
                    ? ColorUtils.setAlphaComponent(primary, 0x22) : Color.TRANSPARENT);
            if (holder.selectIndicatorView != null) {
                if (props.selection_mode == MULTI_MODE) {
                    holder.selectIndicatorView.setVisibility(View.VISIBLE);
                    holder.selectIndicatorView.setImageResource(selected ? R.drawable.baseline_check_circle_24 : R.drawable.ic_circle_outline_24);
                    holder.selectIndicatorView.setColorFilter(selected ? primary
                            : MaterialColors.getColor(itemContext,
                                    com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF888888));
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
