package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;

/**
 * Native Material 3 multi-threaded download manager powered by the embedded Gopeed engine.
 */
public final class GopeedDownloaderActivity extends BaseActivity implements GopeedEngine.EventObserver {

    public static final String EXTRA_URL = "extra_gopeed_url";
    public static final String EXTRA_FILENAME = "extra_gopeed_filename";
    public static final String EXTRA_HEADERS = "extra_gopeed_headers";
    public static final String EXTRA_OPEN_CREATE = "extra_gopeed_open_create";

    private static final int TAB_ACTIVE = 0;
    private static final int TAB_DONE = 1;
    private static final int TAB_ALL = 2;

    private static final int MENU_START_ALL = 101;
    private static final int MENU_PAUSE_ALL = 102;
    private static final int MENU_SETTINGS = 103;

    private MaterialToolbar toolbar;
    private TabLayout tabs;
    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerView;
    private View emptyView;
    private ExtendedFloatingActionButton fabAdd;
    private TaskAdapter adapter;

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<GopeedModels.TaskItem> allTasks = new ArrayList<>();
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private long lastRefreshMs = 0L;
    private int selectedTab = TAB_ACTIVE;
    private boolean pollingActive = false;

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!pollingActive || isFinishing() || isDestroyed()) return;
            refreshTasks(false);
            mainHandler.postDelayed(this, 800L);
        }
    };

    private boolean submitIo(@NonNull Runnable task) {
        if (ioExecutor.isShutdown() || isDestroyed()) return false;
        try {
            ioExecutor.execute(task);
            return true;
        } catch (RejectedExecutionException ignored) {
            return false;
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_gopeed_downloader);

        toolbar = findViewById(R.id.gopeed_toolbar);
        tabs = findViewById(R.id.gopeed_tabs);
        swipeRefresh = findViewById(R.id.gopeed_swipe);
        recyclerView = findViewById(R.id.gopeed_list);
        emptyView = findViewById(R.id.gopeed_empty);
        fabAdd = findViewById(R.id.gopeed_fab_add);

        toolbar.setTitle(R.string.mplite_download_label);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0));
        toolbar.setNavigationOnClickListener(v -> finish());
        setupToolbarMenu();

        tabs.addTab(tabs.newTab().setText(R.string.gopeed_tab_downloading));
        tabs.addTab(tabs.newTab().setText(R.string.gopeed_tab_completed));
        tabs.addTab(tabs.newTab().setText(R.string.gopeed_tab_all));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                selectedTab = tab.getPosition();
                renderFilteredTasks();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });

        adapter = new TaskAdapter();
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setItemAnimator(null);
        recyclerView.setAdapter(adapter);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy > 0 && fabAdd.isExtended()) {
                    fabAdd.shrink();
                } else if (dy < 0 && !fabAdd.isExtended()) {
                    fabAdd.extend();
                }
            }
        });

        swipeRefresh.setOnRefreshListener(() -> refreshTasks(true));
        fabAdd.setOnClickListener(v -> {
            String clipUrl = MPliteDownloadReceiverActivity.readClipboardUrl(this);
            showCreateDownloadDialog(clipUrl, null, null, false);
        });

        GopeedEngine.get().addObserver(this);
        submitIo(() -> {
            try {
                GopeedEngine.get().ensureStarted(this);
                refreshTasks(false);
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showToast(getString(R.string.gopeed_engine_error, safeMsg(t)));
                });
            }
        });

        handleLaunchIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        pollingActive = true;
        mainHandler.removeCallbacks(pollRunnable);
        mainHandler.post(pollRunnable);
    }

    @Override
    protected void onPause() {
        pollingActive = false;
        mainHandler.removeCallbacks(pollRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        pollingActive = false;
        mainHandler.removeCallbacksAndMessages(null);
        GopeedEngine.get().removeObserver(this);
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onTaskEvent(@NonNull GopeedModels.TaskEvent event) {
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            refreshTasks(false);
        });
    }

    private void setupToolbarMenu() {
        Menu menu = toolbar.getMenu();
        menu.clear();
        int colorOnSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0);
        MenuItem startAllItem = menu.add(0, MENU_START_ALL, 0, R.string.gopeed_action_start_all)
                .setIcon(R.drawable.play_24px);
        startAllItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        MenuItem pauseAllItem = menu.add(0, MENU_PAUSE_ALL, 1, R.string.gopeed_action_pause_all)
                .setIcon(R.drawable.pause_24px);
        pauseAllItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        MenuItem settingsItem = menu.add(0, MENU_SETTINGS, 2, R.string.gopeed_settings_title)
                .setIcon(R.drawable.baseline_settings_24);
        settingsItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);

        for (int i = 0; i < menu.size(); i++) {
            MenuItem mi = menu.getItem(i);
            Drawable icon = mi.getIcon();
            if (icon != null) {
                Drawable wrapped = DrawableCompat.wrap(icon.mutate());
                DrawableCompat.setTint(wrapped, colorOnSurface);
                mi.setIcon(wrapped);
            }
        }

        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_START_ALL) {
                runAction(() -> GopeedEngine.get().continueAll(this), null);
                return true;
            } else if (id == MENU_PAUSE_ALL) {
                runAction(() -> GopeedEngine.get().pauseAll(this), null);
                return true;
            } else if (id == MENU_SETTINGS) {
                showSettingsDialog();
                return true;
            }
            return false;
        });
    }

    @SuppressWarnings("unchecked")
    private void handleLaunchIntent(@Nullable Intent intent) {
        if (intent == null) return;
        boolean openCreate = intent.getBooleanExtra(EXTRA_OPEN_CREATE, false);
        String url = intent.getStringExtra(EXTRA_URL);
        String fileName = intent.getStringExtra(EXTRA_FILENAME);
        Map<String, String> headers = null;
        Serializable rawHeaders = intent.getSerializableExtra(EXTRA_HEADERS);
        if (rawHeaders instanceof Map<?, ?>) {
            headers = new HashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) rawHeaders).entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    headers.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
        }
        intent.removeExtra(EXTRA_OPEN_CREATE);
        intent.removeExtra(EXTRA_URL);
        intent.removeExtra(EXTRA_FILENAME);
        intent.removeExtra(EXTRA_HEADERS);

        if (openCreate && !TextUtils.isEmpty(url)) {
            final Map<String, String> finalHeaders = headers;
            recyclerView.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                showCreateDownloadDialog(url, fileName, finalHeaders, true);
            });
        }
    }

    private void refreshTasks(boolean userTriggered) {
        long now = SystemClock.elapsedRealtime();
        if (!userTriggered && (now - lastRefreshMs) < 250L) {
            return;
        }
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        lastRefreshMs = now;
        boolean submitted = submitIo(() -> {
            try {
                List<GopeedModels.TaskItem> fetched = GopeedEngine.get().getTasks(this);
                Collections.reverse(fetched);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    allTasks.clear();
                    allTasks.addAll(fetched);
                    renderFilteredTasks();
                    updateToolbarSpeed();
                    if (swipeRefresh.isRefreshing()) {
                        swipeRefresh.setRefreshing(false);
                    }
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (swipeRefresh.isRefreshing()) {
                        swipeRefresh.setRefreshing(false);
                    }
                    if (userTriggered) {
                        showToast(safeMsg(t));
                    }
                });
            } finally {
                refreshing.set(false);
            }
        });
        if (!submitted) {
            refreshing.set(false);
        }
    }

    private void updateToolbarSpeed() {
        long totalSpeed = 0L;
        int activeCount = 0;
        for (GopeedModels.TaskItem item : allTasks) {
            if (item != null && item.isActive()) {
                activeCount++;
                totalSpeed += item.getSpeed();
            }
        }
        if (activeCount > 0) {
            toolbar.setSubtitle(getString(
                    R.string.gopeed_toolbar_speed_subtitle,
                    activeCount,
                    Formatter.formatShortFileSize(this, totalSpeed) + "/s"));
        } else {
            toolbar.setSubtitle(getString(R.string.gopeed_toolbar_idle_subtitle,
                    GopeedPrefs.getConnections(this)));
        }
    }

    private void renderFilteredTasks() {
        List<GopeedModels.TaskItem> filtered = new ArrayList<>();
        for (GopeedModels.TaskItem item : allTasks) {
            if (item == null) continue;
            if (selectedTab == TAB_ACTIVE && !item.isDone()) {
                filtered.add(item);
            } else if (selectedTab == TAB_DONE && item.isDone()) {
                filtered.add(item);
            } else if (selectedTab == TAB_ALL) {
                filtered.add(item);
            }
        }
        adapter.submit(filtered);
        emptyView.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showCreateDownloadDialog(@Nullable String initialUrl,
                                          @Nullable String initialFileName,
                                          @Nullable Map<String, String> initialHeaders,
                                          boolean autoResolve) {
        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(8), pad, dp(12));
        scroll.addView(root);

        TextInputLayout urlLayout = createInputLayout(getString(R.string.gopeed_hint_url));
        TextInputEditText urlInput = new TextInputEditText(urlLayout.getContext());
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        urlInput.setMaxLines(4);
        if (!TextUtils.isEmpty(initialUrl)) urlInput.setText(initialUrl);
        urlLayout.addView(urlInput);
        root.addView(urlLayout);

        LinearLayout resolveRow = new LinearLayout(this);
        resolveRow.setOrientation(LinearLayout.HORIZONTAL);
        resolveRow.setPadding(0, dp(8), 0, dp(8));

        MaterialButton resolveBtn = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        resolveBtn.setText(R.string.gopeed_action_resolve);
        resolveRow.addView(resolveBtn);

        TextView resolveStatus = new TextView(this);
        resolveStatus.setPadding(dp(12), 0, 0, 0);
        resolveStatus.setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        resolveRow.addView(resolveStatus, statusLp);
        root.addView(resolveRow);

        TextInputLayout nameLayout = createInputLayout(getString(R.string.gopeed_hint_filename));
        TextInputEditText nameInput = new TextInputEditText(nameLayout.getContext());
        if (!TextUtils.isEmpty(initialFileName)) nameInput.setText(initialFileName);
        nameLayout.addView(nameInput);
        root.addView(nameLayout);

        TextInputLayout dirLayout = createInputLayout(getString(R.string.gopeed_hint_save_dir));
        TextInputEditText dirInput = new TextInputEditText(dirLayout.getContext());
        dirInput.setText(GopeedPrefs.getDownloadDir(this));
        dirLayout.addView(dirInput);
        root.addView(dirLayout);

        TextView connLabel = new TextView(this);
        connLabel.setText(R.string.gopeed_label_connections);
        connLabel.setPadding(0, dp(10), 0, dp(4));
        connLabel.setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0));
        root.addView(connLabel);

        ChipGroup connGroup = new ChipGroup(this);
        connGroup.setSingleSelection(true);
        connGroup.setSelectionRequired(true);
        int[] presets = {1, 8, 16, 32, 64, 128};
        int savedConn = GopeedPrefs.getConnections(this);
        int selectedChipId = View.NO_ID;
        for (int p : presets) {
            Chip chip = new Chip(this);
            chip.setId(View.generateViewId());
            chip.setText(String.valueOf(p));
            chip.setTag(p);
            chip.setCheckable(true);
            connGroup.addView(chip);
            if (p == savedConn) selectedChipId = chip.getId();
        }
        if (selectedChipId == View.NO_ID) {
            selectedChipId = connGroup.getChildAt(2).getId(); // 16
        }
        connGroup.check(selectedChipId);
        root.addView(connGroup);

        boolean hasInitialAdvanced = initialHeaders != null && !initialHeaders.isEmpty();
        MaterialButton advancedToggle = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dp(8);
        advancedToggle.setLayoutParams(toggleLp);
        root.addView(advancedToggle);

        LinearLayout advancedContainer = new LinearLayout(this);
        advancedContainer.setOrientation(LinearLayout.VERTICAL);
        advancedContainer.setVisibility(hasInitialAdvanced ? View.VISIBLE : View.GONE);
        root.addView(advancedContainer);

        Runnable updateAdvancedLabel = () -> {
            boolean expanded = advancedContainer.getVisibility() == View.VISIBLE;
            advancedToggle.setText(expanded
                    ? "▲ " + getString(R.string.gopeed_hint_referer) + " / Cookie / UA"
                    : "▼ " + getString(R.string.gopeed_hint_referer) + " / Cookie / UA");
        };
        updateAdvancedLabel.run();
        advancedToggle.setOnClickListener(v -> {
            advancedContainer.setVisibility(
                    advancedContainer.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            updateAdvancedLabel.run();
        });

        TextInputLayout refLayout = createInputLayout(getString(R.string.gopeed_hint_referer));
        TextInputEditText refInput = new TextInputEditText(refLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("Referer")) {
            refInput.setText(initialHeaders.get("Referer"));
        }
        refLayout.addView(refInput);
        advancedContainer.addView(refLayout);

        TextInputLayout cookieLayout = createInputLayout(getString(R.string.gopeed_hint_cookie));
        TextInputEditText cookieInput = new TextInputEditText(cookieLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("Cookie")) {
            cookieInput.setText(initialHeaders.get("Cookie"));
        }
        cookieLayout.addView(cookieInput);
        advancedContainer.addView(cookieLayout);

        TextInputLayout uaLayout = createInputLayout(getString(R.string.gopeed_hint_ua));
        TextInputEditText uaInput = new TextInputEditText(uaLayout.getContext());
        if (initialHeaders != null && initialHeaders.containsKey("User-Agent")) {
            uaInput.setText(initialHeaders.get("User-Agent"));
        }
        uaLayout.addView(uaInput);
        advancedContainer.addView(uaLayout);

        MaterialCheckBox skipCertCheck = new MaterialCheckBox(this);
        skipCertCheck.setText(R.string.gopeed_skip_verify_cert);
        advancedContainer.addView(skipCertCheck);

        LinearLayout filesContainer = new LinearLayout(this);
        filesContainer.setOrientation(LinearLayout.VERTICAL);
        filesContainer.setPadding(0, dp(8), 0, 0);
        root.addView(filesContainer);

        AtomicReference<String> resolvedIdRef = new AtomicReference<>(null);
        List<CheckBox> fileCheckBoxes = new ArrayList<>();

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
        skipCertCheck.setOnCheckedChangeListener((buttonView, isChecked) -> resolvedIdRef.set(null));

        Runnable doResolve = () -> {
            String rawUrl = textOf(urlInput);
            if (TextUtils.isEmpty(rawUrl)) {
                showToast(getString(R.string.gopeed_err_empty_url));
                return;
            }
            resolveBtn.setEnabled(false);
            resolveStatus.setText(R.string.gopeed_resolving);
            Map<String, String> headers = GopeedEngine.buildHeaders(
                    textOf(refInput), textOf(cookieInput), textOf(uaInput));
            boolean skipCert = skipCertCheck.isChecked();
            boolean submitted = submitIo(() -> {
                try {
                    GopeedModels.ResolveResult res = GopeedEngine.get().resolve(
                            this, rawUrl, headers, skipCert);
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(res.id);
                        filesContainer.removeAllViews();
                        fileCheckBoxes.clear();
                        if (res.res != null) {
                            String sizeText = res.res.size > 0
                                    ? Formatter.formatShortFileSize(this, res.res.size)
                                    : getString(R.string.gopeed_unknown_size);
                            String rangeTag = res.res.range
                                    ? getString(R.string.gopeed_range_supported)
                                    : getString(R.string.gopeed_range_unsupported);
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
                                TextView header = new TextView(this);
                                header.setText(getString(R.string.gopeed_select_files_count, res.res.files.size()));
                                header.setPadding(0, dp(6), 0, dp(4));
                                header.setTextColor(MaterialColors.getColor(
                                        this, com.google.android.material.R.attr.colorOnSurface, 0));
                                filesContainer.addView(header);
                                for (int i = 0; i < res.res.files.size(); i++) {
                                    GopeedModels.FileInfo f = res.res.files.get(i);
                                    if (f == null) continue;
                                    MaterialCheckBox cb = new MaterialCheckBox(this);
                                    cb.setChecked(true);
                                    cb.setTag(i);
                                    String sz = f.size > 0 ? " (" + Formatter.formatShortFileSize(this, f.size) + ")" : "";
                                    cb.setText(f.name + sz);
                                    filesContainer.addView(cb);
                                    fileCheckBoxes.add(cb);
                                }
                            }
                        } else {
                            resolveStatus.setText(R.string.gopeed_resolve_ok);
                        }
                    });
                } catch (Throwable t) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        resolveBtn.setEnabled(true);
                        resolvedIdRef.set(null);
                        resolveStatus.setText(getString(R.string.gopeed_resolve_failed, safeMsg(t)));
                    });
                }
            });
            if (!submitted) {
                resolveBtn.setEnabled(true);
            }
        };

        resolveBtn.setOnClickListener(v -> doResolve.run());

        AlertDialog dialog = BaseDialog.builder(this)
                .setTitle(R.string.gopeed_new_download)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.gopeed_action_start_download, null)
                .create();

        dialog.setOnShowListener(d -> {
            DialogUtil.keepButtonsHorizontal(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String url = textOf(urlInput);
                if (TextUtils.isEmpty(url)) {
                    showToast(getString(R.string.gopeed_err_empty_url));
                    return;
                }
                String fileName = textOf(nameInput);
                String saveDir = textOf(dirInput);
                if (TextUtils.isEmpty(saveDir)) {
                    saveDir = GopeedPrefs.getDownloadDir(this);
                }
                int connections = GopeedPrefs.getConnections(this);
                int checkedId = connGroup.getCheckedChipId();
                View checkedChip = connGroup.findViewById(checkedId);
                if (checkedChip != null && checkedChip.getTag() instanceof Integer) {
                    connections = (Integer) checkedChip.getTag();
                }
                List<Integer> selectedFiles = null;
                if (!fileCheckBoxes.isEmpty()) {
                    selectedFiles = new ArrayList<>();
                    for (CheckBox cb : fileCheckBoxes) {
                        if (cb.isChecked() && cb.getTag() instanceof Integer) {
                            selectedFiles.add((Integer) cb.getTag());
                        }
                    }
                    if (selectedFiles.isEmpty()) {
                        showToast(getString(R.string.gopeed_err_no_file_selected));
                        return;
                    }
                }
                Map<String, String> headers = GopeedEngine.buildHeaders(
                        textOf(refInput), textOf(cookieInput), textOf(uaInput));
                boolean skipCert = skipCertCheck.isChecked();
                String rid = resolvedIdRef.get();

                final String finalSaveDir = saveDir;
                final int finalConnections = connections;
                final List<Integer> finalSelected = selectedFiles;
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

                boolean submitted = submitIo(() -> {
                    try {
                        GopeedEngine.get().createTask(
                                this, rid, url, headers, fileName,
                                finalSaveDir, finalConnections, finalSelected, skipCert);
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (dialog.isShowing()) {
                                dialog.dismiss();
                            }
                            selectedTab = TAB_ACTIVE;
                            TabLayout.Tab tab = tabs.getTabAt(TAB_ACTIVE);
                            if (tab != null) tab.select();
                            showToast(getString(R.string.gopeed_task_started));
                            refreshTasks(true);
                        });
                    } catch (Throwable t) {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (dialog.isShowing()) {
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                            }
                            showToast(getString(R.string.gopeed_create_failed, safeMsg(t)));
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

    private void showSettingsDialog() {
        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(8), pad, dp(12));
        scroll.addView(root);

        TextInputLayout dirLayout = createInputLayout(getString(R.string.gopeed_settings_dir));
        TextInputEditText dirInput = new TextInputEditText(dirLayout.getContext());
        dirInput.setText(GopeedPrefs.getDownloadDir(this));
        dirLayout.addView(dirInput);
        root.addView(dirLayout);

        TextInputLayout connLayout = createInputLayout(getString(R.string.gopeed_settings_connections));
        TextInputEditText connInput = new TextInputEditText(connLayout.getContext());
        connInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        connInput.setText(String.valueOf(GopeedPrefs.getConnections(this)));
        connLayout.addView(connInput);
        root.addView(connLayout);

        TextInputLayout maxRunLayout = createInputLayout(getString(R.string.gopeed_settings_max_running));
        TextInputEditText maxRunInput = new TextInputEditText(maxRunLayout.getContext());
        maxRunInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        maxRunInput.setText(String.valueOf(GopeedPrefs.getMaxRunning(this)));
        maxRunLayout.addView(maxRunInput);
        root.addView(maxRunLayout);

        TextInputLayout uaLayout = createInputLayout(getString(R.string.gopeed_settings_ua));
        TextInputEditText uaInput = new TextInputEditText(uaLayout.getContext());
        uaInput.setText(GopeedPrefs.getUserAgent(this));
        uaLayout.addView(uaInput);
        root.addView(uaLayout);

        AlertDialog dialog = BaseDialog.builder(this)
                .setTitle(R.string.gopeed_settings_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String dir = textOf(dirInput);
                    int conn = parseIntSafe(textOf(connInput), GopeedPrefs.DEFAULT_CONNECTIONS);
                    int maxRun = parseIntSafe(textOf(maxRunInput), GopeedPrefs.DEFAULT_MAX_RUNNING);
                    String ua = textOf(uaInput);
                    runAction(() -> GopeedEngine.get().applySettings(this, dir, maxRun, conn, ua),
                            getString(R.string.gopeed_settings_saved));
                })
                .create();
        dialog.setOnShowListener(d -> DialogUtil.keepButtonsHorizontal(dialog));
        dialog.show();
    }

    private void showTaskActionsDialog(@NonNull GopeedModels.TaskItem item) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (item.isActive()) {
            labels.add(getString(R.string.gopeed_action_pause));
            actions.add(() -> runAction(() -> GopeedEngine.get().pauseTask(this, item.id), null));
        } else if (!item.isDone()) {
            labels.add(getString(R.string.gopeed_action_resume));
            actions.add(() -> runAction(() -> GopeedEngine.get().continueTask(this, item.id), null));
        }

        String path = item.getResolvedFilePath();
        if (item.isDone() && !TextUtils.isEmpty(path)) {
            File f = new File(path);
            if (f.isFile() && isApkLike(f.getName())) {
                labels.add(getString(R.string.gopeed_action_install_apk));
                actions.add(() -> MPliteInstallerXBridge.installFile(this, f));
            }
            labels.add(getString(R.string.gopeed_action_locate));
            actions.add(() -> locateInFileManager(path));
        } else if (!TextUtils.isEmpty(item.getSaveDir())) {
            labels.add(getString(R.string.gopeed_action_locate_dir));
            actions.add(() -> locateInFileManager(item.getSaveDir()));
        }

        if (!TextUtils.isEmpty(item.getUrl())) {
            labels.add(getString(R.string.gopeed_action_copy_url));
            actions.add(() -> copyToClipboard(item.getUrl()));
        }

        labels.add(getString(R.string.gopeed_action_delete));
        actions.add(() -> showDeleteConfirmDialog(item));

        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(item.getDisplayName())
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < actions.size()) {
                        actions.get(which).run();
                    }
                }));
    }

    private void showDeleteConfirmDialog(@NonNull GopeedModels.TaskItem item) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        MaterialCheckBox deleteFileCheck = new MaterialCheckBox(this);
        deleteFileCheck.setText(R.string.gopeed_delete_local_file);
        deleteFileCheck.setChecked(!item.isDone());
        box.addView(deleteFileCheck);

        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.gopeed_action_delete)
                .setMessage(item.getDisplayName())
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.gopeed_action_delete, (d, w) -> {
                    boolean force = deleteFileCheck.isChecked();
                    runAction(() -> GopeedEngine.get().deleteTask(this, item.id, force), null);
                }));
    }

    private void locateInFileManager(@NonNull String path) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra("locatePath", path);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    private void copyToClipboard(@NonNull String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("url", text));
            showToast(getString(R.string.gopeed_copied));
        }
    }

    private void runAction(@NonNull ThrowingRunnable action, @Nullable String successMsg) {
        submitIo(() -> {
            try {
                action.run();
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!TextUtils.isEmpty(successMsg)) {
                        showToast(successMsg);
                    }
                    refreshTasks(true);
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showToast(safeMsg(t));
                });
            }
        });
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private TextInputLayout createInputLayout(@NonNull String hint) {
        TextInputLayout til = new TextInputLayout(
                this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        til.setHint(hint);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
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

    private static boolean isApkLike(@NonNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".apk") || lower.endsWith(".apks")
                || lower.endsWith(".xapk") || lower.endsWith(".apkm");
    }

    private static String safeMsg(@Nullable Throwable t) {
        if (t == null) return "Error";
        String m = t.getMessage();
        return TextUtils.isEmpty(m) ? t.getClass().getSimpleName() : m;
    }

    private void showToast(@NonNull String msg) {
        MpFeedback.show(this, msg, fabAdd);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @NonNull
    private String formatEta(long remainingBytes, long speedBytesPerSec) {
        if (remainingBytes <= 0L || speedBytesPerSec <= 0L) return "";
        long secs = remainingBytes / speedBytesPerSec;
        if (secs < 60) return secs + "s";
        long mins = secs / 60;
        long remSecs = secs % 60;
        if (mins < 60) return String.format(Locale.US, "%dm %02ds", mins, remSecs);
        long hours = mins / 60;
        long remMins = mins % 60;
        return String.format(Locale.US, "%dh %02dm", hours, remMins);
    }

    private final class TaskAdapter extends RecyclerView.Adapter<TaskViewHolder> {

        private final List<GopeedModels.TaskItem> items = new ArrayList<>();

        void submit(@NonNull List<GopeedModels.TaskItem> data) {
            final List<GopeedModels.TaskItem> oldList = new ArrayList<>(items);
            final List<GopeedModels.TaskItem> newList = new ArrayList<>(data);
            DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
                @Override
                public int getOldListSize() {
                    return oldList.size();
                }

                @Override
                public int getNewListSize() {
                    return newList.size();
                }

                @Override
                public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                    GopeedModels.TaskItem o = oldList.get(oldItemPosition);
                    GopeedModels.TaskItem n = newList.get(newItemPosition);
                    return o != null && n != null && Objects.equals(o.id, n.id);
                }

                @Override
                public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                    GopeedModels.TaskItem o = oldList.get(oldItemPosition);
                    GopeedModels.TaskItem n = newList.get(newItemPosition);
                    if (o == null || n == null) return o == n;
                    return Objects.equals(o.status, n.status)
                            && Objects.equals(o.protocol, n.protocol)
                            && Objects.equals(o.getDisplayName(), n.getDisplayName())
                            && o.getTotalSize() == n.getTotalSize()
                            && o.getDownloadedSize() == n.getDownloadedSize()
                            && o.getSpeed() == n.getSpeed()
                            && o.getProgressPercent() == n.getProgressPercent()
                            && Objects.equals(o.getErrorMessage(), n.getErrorMessage())
                            && Objects.equals(o.getResolvedFilePath(), n.getResolvedFilePath())
                            && Objects.equals(o.getSaveDir(), n.getSaveDir());
                }
            }, false);
            items.clear();
            items.addAll(newList);
            diff.dispatchUpdatesTo(this);
        }

        @NonNull
        @Override
        public TaskViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_gopeed_task, parent, false);
            return new TaskViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull TaskViewHolder holder, int position) {
            GopeedModels.TaskItem item = items.get(position);
            holder.bind(item);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private final class TaskViewHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView meta;
        final ImageButton btnPrimary;
        final ImageButton btnMore;
        final LinearProgressIndicator progress;
        final TextView statusLeft;
        final TextView statusRight;

        TaskViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.task_icon);
            name = itemView.findViewById(R.id.task_name);
            meta = itemView.findViewById(R.id.task_meta);
            btnPrimary = itemView.findViewById(R.id.task_btn_primary);
            btnMore = itemView.findViewById(R.id.task_btn_more);
            progress = itemView.findViewById(R.id.task_progress);
            statusLeft = itemView.findViewById(R.id.task_status_left);
            statusRight = itemView.findViewById(R.id.task_status_right);
        }

        void bind(@NonNull GopeedModels.TaskItem item) {
            String displayName = item.getDisplayName();
            name.setText(displayName);

            if (isApkLike(displayName)) {
                icon.setImageResource(R.drawable.apk_document_24px);
            } else {
                icon.setImageResource(R.drawable.cloud_download_24px);
            }

            long total = item.getTotalSize();
            long downloaded = item.getDownloadedSize();
            String proto = !TextUtils.isEmpty(item.protocol)
                    ? item.protocol.toUpperCase(Locale.ROOT)
                    : "HTTP";
            String dlStr = Formatter.formatShortFileSize(GopeedDownloaderActivity.this, downloaded);
            String totalStr = total > 0
                    ? Formatter.formatShortFileSize(GopeedDownloaderActivity.this, total)
                    : getString(R.string.gopeed_unknown_size);
            meta.setText(proto + " · " + dlStr + " / " + totalStr);

            int percent = item.getProgressPercent();
            if (item.isDone()) {
                progress.setVisibility(View.GONE);
                statusLeft.setText(R.string.gopeed_status_done);
                statusRight.setText(total > 0 ? totalStr : dlStr);
                btnPrimary.setImageResource(isApkLike(displayName)
                        ? R.drawable.baseline_open_in_new_24
                        : R.drawable.folder_24px);
                btnPrimary.setOnClickListener(v -> {
                    String path = item.getResolvedFilePath();
                    if (!TextUtils.isEmpty(path)) {
                        File f = new File(path);
                        if (f.isFile() && isApkLike(f.getName())) {
                            MPliteInstallerXBridge.installFile(GopeedDownloaderActivity.this, f);
                        } else {
                            locateInFileManager(path);
                        }
                    }
                });
            } else {
                progress.setVisibility(View.VISIBLE);
                if (percent >= 0) {
                    progress.setProgressCompat(percent, false);
                } else if (item.isRunning()) {
                    if (!progress.isIndeterminate()) {
                        progress.setVisibility(View.INVISIBLE);
                        progress.setIndeterminate(true);
                        progress.setVisibility(View.VISIBLE);
                    }
                } else {
                    progress.setProgressCompat(0, false);
                }

                if (item.isRunning()) {
                    long speed = item.getSpeed();
                    String speedStr = Formatter.formatShortFileSize(GopeedDownloaderActivity.this, speed) + "/s";
                    String eta = formatEta(Math.max(0L, total - downloaded), speed);
                    statusLeft.setText(TextUtils.isEmpty(eta)
                            ? getString(R.string.gopeed_status_downloading)
                            : getString(R.string.gopeed_status_eta, eta));
                    statusRight.setText(percent >= 0 ? (speedStr + " · " + percent + "%") : speedStr);
                    btnPrimary.setImageResource(R.drawable.pause_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().pauseTask(GopeedDownloaderActivity.this, item.id), null));
                } else if (item.isError()) {
                    String err = item.getErrorMessage();
                    statusLeft.setText(TextUtils.isEmpty(err)
                            ? getString(R.string.gopeed_status_error)
                            : getString(R.string.gopeed_status_error_detail, err));
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    btnPrimary.setImageResource(R.drawable.play_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().continueTask(GopeedDownloaderActivity.this, item.id), null));
                } else if (item.isPaused()) {
                    statusLeft.setText(R.string.gopeed_status_paused);
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    btnPrimary.setImageResource(R.drawable.play_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().continueTask(GopeedDownloaderActivity.this, item.id), null));
                } else {
                    statusLeft.setText(R.string.gopeed_status_waiting);
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    btnPrimary.setImageResource(R.drawable.pause_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().pauseTask(GopeedDownloaderActivity.this, item.id), null));
                }
            }

            btnMore.setOnClickListener(v -> showTaskActionsDialog(item));
            itemView.setOnClickListener(v -> showTaskActionsDialog(item));
        }
    }
}
