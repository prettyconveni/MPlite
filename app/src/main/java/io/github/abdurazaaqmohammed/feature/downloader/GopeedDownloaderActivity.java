package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;

/**
 * Native Material 3 multi-threaded download manager powered by the embedded Gopeed engine.
 * Features live speed dashboard, search &amp; sort, multi-select batch actions, rich task cards,
 * live task detail inspector, batch download creation, torrent &amp; directory pickers, and full settings.
 */
public final class GopeedDownloaderActivity extends BaseActivity
        implements GopeedEngine.EventObserver, GopeedDialogs.Host {

    public static final String EXTRA_URL = "extra_gopeed_url";
    public static final String EXTRA_FILENAME = "extra_gopeed_filename";
    public static final String EXTRA_HEADERS = "extra_gopeed_headers";
    public static final String EXTRA_OPEN_CREATE = "extra_gopeed_open_create";

    private static final int TAB_ACTIVE = 0;
    private static final int TAB_DONE = 1;
    private static final int TAB_ALL = 2;

    private static final int MENU_START_ALL = 101;
    private static final int MENU_PAUSE_ALL = 102;
    private static final int MENU_RETRY_FAILED = 103;
    private static final int MENU_CLEAR_DONE = 104;
    private static final int MENU_MULTI_SELECT = 105;
    private static final int MENU_OPEN_TORRENT = 106;
    private static final int MENU_SETTINGS = 107;

    private MaterialToolbar toolbar;
    private TextView dashDlSpeed;
    private TextView dashUlSpeed;
    private TextView dashSummary;
    private View searchBar;
    private TextInputEditText searchInput;
    private View selectionBar;
    private TextView selCountView;
    private TabLayout tabs;
    private SwipeRefreshLayout swipeRefresh;
    private RecyclerView recyclerView;
    private static final Pattern RFC3339_PATTERN = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})?$");

    private View emptyView;
    private TextView emptyTitleView;
    private TextView emptySubtitleView;
    private View emptyActionsView;
    private ExtendedFloatingActionButton fabAdd;
    private TaskAdapter adapter;

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<GopeedModels.TaskItem> allTasks = new ArrayList<>();
    private final List<GopeedModels.TaskItem> visibleTasks = new ArrayList<>();
    private final Set<String> selectedIds = new LinkedHashSet<>();
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private long lastRefreshMs = 0L;
    private int selectedTab = TAB_ACTIVE;
    private int sortMode = GopeedPrefs.SORT_NEWEST;
    private String searchQuery = "";
    private boolean selectionMode = false;
    private static final long POLL_INTERVAL_ACTIVE_MS = 800L;
    private static final long POLL_INTERVAL_IDLE_MS = 4000L;
    private boolean pollingActive = false;
    private volatile boolean hasActiveTasks = true;

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!pollingActive || isFinishing() || isDestroyed()) return;
            refreshTasks(false);
            long delay = hasActiveTasks ? POLL_INTERVAL_ACTIVE_MS : POLL_INTERVAL_IDLE_MS;
            mainHandler.postDelayed(this, delay);
        }
    };

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Override
    @NonNull
    public Context getContext() {
        return this;
    }

    @Override
    public boolean isUiDead() {
        return isFinishing() || isDestroyed();
    }

    @Override
    public boolean submitIo(@NonNull Runnable task) {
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

        sortMode = GopeedPrefs.getSortMode(this);

        toolbar = findViewById(R.id.gopeed_toolbar);
        dashDlSpeed = findViewById(R.id.gopeed_dash_dl_speed);
        dashUlSpeed = findViewById(R.id.gopeed_dash_ul_speed);
        dashSummary = findViewById(R.id.gopeed_dash_summary);
        searchBar = findViewById(R.id.gopeed_search_bar);
        searchInput = findViewById(R.id.gopeed_search_input);
        selectionBar = findViewById(R.id.gopeed_selection_bar);
        selCountView = findViewById(R.id.gopeed_sel_count);
        tabs = findViewById(R.id.gopeed_tabs);
        swipeRefresh = findViewById(R.id.gopeed_swipe);
        recyclerView = findViewById(R.id.gopeed_list);
        emptyView = findViewById(R.id.gopeed_empty);
        emptyTitleView = findViewById(R.id.gopeed_empty_title);
        emptySubtitleView = findViewById(R.id.gopeed_empty_subtitle);
        MaterialButton emptyNewBtn = findViewById(R.id.gopeed_empty_btn_new);
        MaterialButton emptyTorBtn = findViewById(R.id.gopeed_empty_btn_torrent);
        if (emptyNewBtn != null && emptyNewBtn.getParent() instanceof View) {
            emptyActionsView = (View) emptyNewBtn.getParent();
        }
        fabAdd = findViewById(R.id.gopeed_fab_add);

        toolbar.setTitle(R.string.mplite_download_label);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0));
        toolbar.setNavigationOnClickListener(v -> {
            if (selectionMode) {
                exitSelectionMode();
            } else {
                finish();
            }
        });
        setupToolbarMenu();
        setupDashboardAndSearch();
        setupSelectionBar();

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
            String initialInput = readClipboardForCreate();
            GopeedDialogs.showCreateDownloadDialog(this, initialInput, null, null, false);
        });

        if (emptyNewBtn != null) {
            emptyNewBtn.setOnClickListener(v -> {
                String initialInput = readClipboardForCreate();
                GopeedDialogs.showCreateDownloadDialog(this, initialInput, null, null, false);
            });
        }
        if (emptyTorBtn != null) {
            emptyTorBtn.setOnClickListener(v -> GopeedDialogs.showTorrentPicker(this, path ->
                    GopeedDialogs.showCreateDownloadDialog(this, path, null, null, true)));
        }

        GopeedEngine.get().addObserver(this);
        submitIo(() -> {
            try {
                GopeedEngine.get().ensureStarted(this);
                refreshTasks(false);
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isUiDead()) return;
                    showToast(getString(R.string.gopeed_engine_error, safeMsg(t)));
                });
            }
        });

        handleLaunchIntent(getIntent());
    }

    @Nullable
    private String readClipboardForCreate() {
        String raw = MPliteDownloadReceiverActivity.readClipboardRawText(this);
        if (!TextUtils.isEmpty(raw) && GopeedEngine.parseCurlCommand(raw) != null) {
            return raw;
        }
        return MPliteDownloadReceiverActivity.readClipboardUrl(this);
    }

    private void closeSearchBar() {
        if (searchBar == null) return;
        searchBar.setVisibility(View.GONE);
        if (searchInput != null) {
            searchInput.setText("");
            searchInput.clearFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
            }
        }
        searchQuery = "";
        renderFilteredTasks();
    }

    private void setupDashboardAndSearch() {
        ImageButton searchToggle = findViewById(R.id.gopeed_btn_search_toggle);
        ImageButton sortBtn = findViewById(R.id.gopeed_btn_sort);
        if (searchToggle != null) {
            searchToggle.setOnClickListener(v -> {
                boolean show = searchBar.getVisibility() != View.VISIBLE;
                if (!show) {
                    closeSearchBar();
                } else {
                    searchBar.setVisibility(View.VISIBLE);
                    if (searchInput != null) {
                        searchInput.requestFocus();
                        searchInput.post(() -> {
                            if (isUiDead()) return;
                            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                            if (imm != null) {
                                imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
                            }
                        });
                    }
                }
            });
        }
        if (sortBtn != null) {
            sortBtn.setOnClickListener(v -> showSortDialog());
        }
        if (searchInput != null) {
            searchInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                    renderFilteredTasks();
                }
            });
        }
    }

    private void setupSelectionBar() {
        ImageButton selClose = findViewById(R.id.gopeed_sel_close);
        ImageButton selAll = findViewById(R.id.gopeed_sel_all);
        ImageButton selStart = findViewById(R.id.gopeed_sel_start);
        ImageButton selPause = findViewById(R.id.gopeed_sel_pause);
        ImageButton selDelete = findViewById(R.id.gopeed_sel_delete);

        if (selClose != null) selClose.setOnClickListener(v -> exitSelectionMode());
        if (selAll != null) {
            selAll.setOnClickListener(v -> {
                boolean allSelected = !visibleTasks.isEmpty() && selectedIds.size() >= visibleTasks.size();
                selectedIds.clear();
                if (!allSelected) {
                    for (GopeedModels.TaskItem item : visibleTasks) {
                        if (item != null && !TextUtils.isEmpty(item.id)) {
                            selectedIds.add(item.id);
                        }
                    }
                }
                updateSelectionUi();
                adapter.notifyDataSetChanged();
            });
        }
        if (selStart != null) {
            selStart.setOnClickListener(v -> {
                List<String> ids = new ArrayList<>(selectedIds);
                if (ids.isEmpty()) return;
                submitIo(() -> {
                    int ok = 0;
                    int fail = 0;
                    for (String id : ids) {
                        try {
                            GopeedEngine.get().continueTask(this, id);
                            ok++;
                        } catch (Throwable ignored) {
                            fail++;
                        }
                    }
                    final int finalOk = ok;
                    final int finalFail = fail;
                    mainHandler.post(() -> {
                        if (isUiDead()) return;
                        String msg = getString(R.string.gopeed_action_resume) + ": " + finalOk
                                + (finalFail > 0 ? " · " + getString(R.string.gopeed_status_error) + ": " + finalFail : "");
                        showToast(msg);
                        refreshTasks(true);
                    });
                });
                exitSelectionMode();
            });
        }
        if (selPause != null) {
            selPause.setOnClickListener(v -> {
                List<String> ids = new ArrayList<>(selectedIds);
                if (ids.isEmpty()) return;
                submitIo(() -> {
                    int ok = 0;
                    int fail = 0;
                    for (String id : ids) {
                        try {
                            GopeedEngine.get().pauseTask(this, id);
                            ok++;
                        } catch (Throwable ignored) {
                            fail++;
                        }
                    }
                    final int finalOk = ok;
                    final int finalFail = fail;
                    mainHandler.post(() -> {
                        if (isUiDead()) return;
                        String msg = getString(R.string.gopeed_action_pause) + ": " + finalOk
                                + (finalFail > 0 ? " · " + getString(R.string.gopeed_status_error) + ": " + finalFail : "");
                        showToast(msg);
                        refreshTasks(true);
                    });
                });
                exitSelectionMode();
            });
        }
        if (selDelete != null) {
            selDelete.setOnClickListener(v -> showBatchDeleteConfirmDialog(new ArrayList<>(selectedIds)));
        }
    }

    private void enterSelectionMode(@Nullable String initialTaskId) {
        selectionMode = true;
        selectedIds.clear();
        if (!TextUtils.isEmpty(initialTaskId)) {
            selectedIds.add(initialTaskId);
        }
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void updateSelectionUi() {
        selectionBar.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        selCountView.setText(getString(R.string.gopeed_selected_count, selectedIds.size()));
    }

    private void showSortDialog() {
        String[] labels = {
                getString(R.string.gopeed_sort_newest),
                getString(R.string.gopeed_sort_oldest),
                getString(R.string.gopeed_sort_name),
                getString(R.string.gopeed_sort_size),
                getString(R.string.gopeed_sort_progress)
        };
        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.gopeed_sort_title)
                .setSingleChoiceItems(labels, sortMode, (d, which) -> {
                    sortMode = which;
                    GopeedPrefs.setSortMode(this, sortMode);
                    d.dismiss();
                    renderFilteredTasks();
                }));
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
    public void onBackPressed() {
        if (searchBar != null && searchBar.getVisibility() == View.VISIBLE) {
            closeSearchBar();
            return;
        }
        if (selectionMode) {
            exitSelectionMode();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onTaskEvent(@NonNull GopeedModels.TaskEvent event) {
        final boolean isTerminal = event.type != null
                && ("task.done".equalsIgnoreCase(event.type)
                || "task.error".equalsIgnoreCase(event.type)
                || "done".equalsIgnoreCase(event.type)
                || "error".equalsIgnoreCase(event.type));
        mainHandler.post(() -> {
            if (isUiDead()) return;
            refreshTasks(isTerminal);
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

        menu.add(0, MENU_OPEN_TORRENT, 3, R.string.gopeed_action_open_torrent);
        menu.add(0, MENU_MULTI_SELECT, 4, R.string.gopeed_action_multi_select);
        menu.add(0, MENU_RETRY_FAILED, 5, R.string.gopeed_action_retry_failed);
        menu.add(0, MENU_CLEAR_DONE, 6, R.string.gopeed_action_clear_done);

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
                GopeedDialogs.showSettingsDialog(this);
                return true;
            } else if (id == MENU_OPEN_TORRENT) {
                GopeedDialogs.showTorrentPicker(this, path ->
                        GopeedDialogs.showCreateDownloadDialog(this, path, null, null, true));
                return true;
            } else if (id == MENU_MULTI_SELECT) {
                if (selectionMode) exitSelectionMode();
                else enterSelectionMode(null);
                return true;
            } else if (id == MENU_RETRY_FAILED) {
                retryAllFailedTasks();
                return true;
            } else if (id == MENU_CLEAR_DONE) {
                clearCompletedTasks();
                return true;
            }
            return false;
        });
    }

    private void retryAllFailedTasks() {
        List<String> failedIds = new ArrayList<>();
        for (GopeedModels.TaskItem item : allTasks) {
            if (item != null && item.isError() && !TextUtils.isEmpty(item.id)) {
                failedIds.add(item.id);
            }
        }
        if (failedIds.isEmpty()) {
            showToast(getString(R.string.gopeed_no_failed_tasks));
            return;
        }
        submitIo(() -> {
            int ok = 0;
            int fail = 0;
            for (String id : failedIds) {
                try {
                    GopeedEngine.get().continueTask(this, id);
                    ok++;
                } catch (Throwable ignored) {
                    fail++;
                }
            }
            final int finalOk = ok;
            final int finalFail = fail;
            mainHandler.post(() -> {
                if (isUiDead()) return;
                String msg = finalFail == 0
                        ? getString(R.string.gopeed_retried_failed, finalOk)
                        : (getString(R.string.gopeed_retried_failed, finalOk)
                        + " · " + getString(R.string.gopeed_status_error) + ": " + finalFail);
                showToast(msg);
                refreshTasks(true);
            });
        });
    }

    private void clearCompletedTasks() {
        List<String> doneIds = new ArrayList<>();
        for (GopeedModels.TaskItem item : allTasks) {
            if (item != null && item.isDone() && !TextUtils.isEmpty(item.id)) {
                doneIds.add(item.id);
            }
        }
        if (doneIds.isEmpty()) {
            showToast(getString(R.string.gopeed_no_done_tasks));
            return;
        }
        showBatchDeleteConfirmDialog(doneIds);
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
                if (isUiDead()) return;
                GopeedDialogs.showCreateDownloadDialog(this, url, fileName, finalHeaders, true);
            });
        }
    }

    @Override
    public void onTaskCreated() {
        selectedTab = TAB_ACTIVE;
        TabLayout.Tab tab = tabs.getTabAt(TAB_ACTIVE);
        if (tab != null) tab.select();
        refreshTasks(true);
    }

    @Override
    public void refreshTasks(boolean userTriggered) {
        long now = SystemClock.elapsedRealtime();
        if (!userTriggered && (now - lastRefreshMs) < 250L) {
            return;
        }
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        if (userTriggered) {
            hasActiveTasks = true;
            if (pollingActive) {
                mainHandler.removeCallbacks(pollRunnable);
                mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_ACTIVE_MS);
            }
        }
        lastRefreshMs = now;
        boolean submitted = submitIo(() -> {
            try {
                List<GopeedModels.TaskItem> fetched = GopeedEngine.get().getTasks(this);
                Collections.reverse(fetched);
                mainHandler.post(() -> {
                    if (isUiDead()) return;
                    allTasks.clear();
                    allTasks.addAll(fetched);
                    if (selectionMode && !selectedIds.isEmpty()) {
                        Set<String> liveIds = new LinkedHashSet<>();
                        for (GopeedModels.TaskItem item : allTasks) {
                            if (item != null && !TextUtils.isEmpty(item.id)) {
                                liveIds.add(item.id);
                            }
                        }
                        if (selectedIds.retainAll(liveIds)) {
                            updateSelectionUi();
                        }
                    }
                    updateTabBadgesAndDashboard();
                    renderFilteredTasks();
                    if (swipeRefresh.isRefreshing()) {
                        swipeRefresh.setRefreshing(false);
                    }
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isUiDead()) return;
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

    @Override
    @Nullable
    public GopeedModels.TaskItem findLatestTask(@NonNull String taskId) {
        for (GopeedModels.TaskItem item : allTasks) {
            if (item != null && Objects.equals(item.id, taskId)) {
                return item;
            }
        }
        return null;
    }

    private void updateTabBadgesAndDashboard() {
        long totalDlSpeed = 0L;
        long totalUlSpeed = 0L;
        int activeCount = 0;
        int runningCount = 0;
        int waitingCount = 0;
        int doneCount = 0;
        int errorCount = 0;

        for (GopeedModels.TaskItem item : allTasks) {
            if (item == null) continue;
            if (item.isDone()) {
                doneCount++;
            } else {
                activeCount++;
                if (item.isRunning()) {
                    runningCount++;
                    totalDlSpeed += item.getSpeed();
                } else if (item.isActive()) {
                    waitingCount++;
                }
                if (item.isError()) {
                    errorCount++;
                }
            }
            totalUlSpeed += item.getUploadSpeed();
        }

        TabLayout.Tab t0 = tabs.getTabAt(TAB_ACTIVE);
        TabLayout.Tab t1 = tabs.getTabAt(TAB_DONE);
        TabLayout.Tab t2 = tabs.getTabAt(TAB_ALL);
        if (t0 != null) t0.setText(getString(R.string.gopeed_tab_downloading) + " (" + activeCount + ")");
        if (t1 != null) t1.setText(getString(R.string.gopeed_tab_completed) + " (" + doneCount + ")");
        if (t2 != null) t2.setText(getString(R.string.gopeed_tab_all) + " (" + allTasks.size() + ")");

        dashDlSpeed.setText("↓ " + Formatter.formatShortFileSize(this, totalDlSpeed) + "/s");
        if (totalUlSpeed > 0L) {
            dashUlSpeed.setVisibility(View.VISIBLE);
            dashUlSpeed.setText("↑ " + Formatter.formatShortFileSize(this, totalUlSpeed) + "/s");
        } else {
            dashUlSpeed.setVisibility(View.GONE);
        }

        hasActiveTasks = runningCount > 0 || waitingCount > 0 || totalUlSpeed > 0L;
        if (runningCount > 0) {
            dashSummary.setText(getString(R.string.gopeed_dash_active_summary,
                    runningCount, doneCount, GopeedPrefs.getConnections(this)));
        } else if (errorCount > 0) {
            dashSummary.setText(getString(R.string.gopeed_dash_error_summary,
                    errorCount, doneCount, GopeedPrefs.getConnections(this)));
        } else {
            dashSummary.setText(getString(R.string.gopeed_dash_idle_summary,
                    allTasks.size(), doneCount, GopeedPrefs.getConnections(this)));
        }
    }

    private void renderFilteredTasks() {
        List<GopeedModels.TaskItem> filtered = new ArrayList<>();
        for (GopeedModels.TaskItem item : allTasks) {
            if (item == null) continue;
            if (selectedTab == TAB_ACTIVE && item.isDone()) continue;
            if (selectedTab == TAB_DONE && !item.isDone()) continue;
            if (!TextUtils.isEmpty(searchQuery)) {
                String hay = (item.getDisplayName() + " " + item.getUrl() + " "
                        + (item.protocol != null ? item.protocol : "")).toLowerCase(Locale.ROOT);
                if (!hay.contains(searchQuery)) continue;
            }
            filtered.add(item);
        }

        if (sortMode == GopeedPrefs.SORT_NEWEST) {
            filtered.sort((a, b) -> compareCreatedAt(b, a));
        } else if (sortMode == GopeedPrefs.SORT_OLDEST) {
            filtered.sort(GopeedDownloaderActivity::compareCreatedAt);
        } else if (sortMode == GopeedPrefs.SORT_NAME) {
            filtered.sort(Comparator.comparing(a -> a.getDisplayName().toLowerCase(Locale.ROOT)));
        } else if (sortMode == GopeedPrefs.SORT_SIZE) {
            filtered.sort((a, b) -> Long.compare(b.getTotalSize(), a.getTotalSize()));
        } else if (sortMode == GopeedPrefs.SORT_PROGRESS) {
            filtered.sort((a, b) -> Integer.compare(b.getProgressPercent(), a.getProgressPercent()));
        }

        visibleTasks.clear();
        visibleTasks.addAll(filtered);
        adapter.submit(filtered);
        boolean isEmpty = filtered.isEmpty();
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        if (isEmpty && emptyTitleView != null && emptySubtitleView != null) {
            if (!TextUtils.isEmpty(searchQuery)) {
                emptyTitleView.setText(R.string.no_matches_found);
                emptySubtitleView.setText(searchQuery);
                if (emptyActionsView != null) emptyActionsView.setVisibility(View.GONE);
            } else {
                emptyTitleView.setText(R.string.gopeed_empty_title);
                emptySubtitleView.setText(R.string.gopeed_empty_subtitle);
                if (emptyActionsView != null) emptyActionsView.setVisibility(View.VISIBLE);
            }
        }
    }

    private static int compareCreatedAt(@NonNull GopeedModels.TaskItem a, @NonNull GopeedModels.TaskItem b) {
        long ta = parseCreatedAtMillis(a.createdAt);
        long tb = parseCreatedAtMillis(b.createdAt);
        if (ta != Long.MIN_VALUE && tb != Long.MIN_VALUE && ta != tb) {
            return Long.compare(ta, tb);
        }
        String sa = a.createdAt != null ? a.createdAt : "";
        String sb = b.createdAt != null ? b.createdAt : "";
        int cmp = sa.compareTo(sb);
        if (cmp != 0) return cmp;
        String ida = a.id != null ? a.id : "";
        String idb = b.id != null ? b.id : "";
        return ida.compareTo(idb);
    }

    private static long parseCreatedAtMillis(@Nullable String raw) {
        if (TextUtils.isEmpty(raw)) return Long.MIN_VALUE;
        Matcher m = RFC3339_PATTERN.matcher(raw.trim());
        if (!m.matches()) return Long.MIN_VALUE;
        try {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2)) - 1;
            int day = Integer.parseInt(m.group(3));
            int hour = Integer.parseInt(m.group(4));
            int minute = Integer.parseInt(m.group(5));
            int second = Integer.parseInt(m.group(6));
            int millis = 0;
            String frac = m.group(7);
            if (frac != null && !frac.isEmpty()) {
                String padded = (frac + "000").substring(0, 3);
                millis = Integer.parseInt(padded);
            }
            String tz = m.group(8);
            TimeZone zone = TimeZone.getTimeZone("UTC");
            if (tz != null && !"Z".equalsIgnoreCase(tz)) {
                String cleanTz = tz.contains(":") ? tz : (tz.substring(0, 3) + ":" + tz.substring(3));
                zone = TimeZone.getTimeZone("GMT" + cleanTz);
            }
            Calendar cal = Calendar.getInstance(zone);
            cal.set(year, month, day, hour, minute, second);
            cal.set(Calendar.MILLISECOND, millis);
            return cal.getTimeInMillis();
        } catch (Throwable ignored) {
            return Long.MIN_VALUE;
        }
    }

    private void showTaskActionsDialog(@NonNull GopeedModels.TaskItem item) {
        if (item.isDone()) {
            submitIo(() -> {
                String path = item.getResolvedFilePath();
                boolean isFile = false;
                String fileName = null;
                if (!TextUtils.isEmpty(path)) {
                    File f = new File(path);
                    isFile = f.isFile();
                    fileName = f.getName();
                }
                final String finalPath = path;
                final boolean finalIsFile = isFile;
                final String finalFileName = fileName;
                mainHandler.post(() -> {
                    if (isUiDead()) return;
                    presentTaskActionsDialog(item, finalPath, finalIsFile, finalFileName);
                });
            });
            return;
        }
        presentTaskActionsDialog(item, null, false, null);
    }

    private void presentTaskActionsDialog(@NonNull GopeedModels.TaskItem item,
                                          @Nullable String resolvedPath,
                                          boolean isResolvedFile,
                                          @Nullable String resolvedFileName) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        labels.add(getString(R.string.gopeed_action_details));
        actions.add(() -> GopeedDialogs.showTaskDetailDialog(this, item));

        if (item.isActive()) {
            labels.add(getString(R.string.gopeed_action_pause));
            actions.add(() -> runAction(() -> GopeedEngine.get().pauseTask(this, item.id), null));
        } else if (!item.isDone()) {
            labels.add(getString(R.string.gopeed_action_resume));
            actions.add(() -> runAction(() -> GopeedEngine.get().continueTask(this, item.id), null));
        }

        if (item.isDone() && !TextUtils.isEmpty(resolvedPath)) {
            File f = new File(resolvedPath);
            if (isResolvedFile && resolvedFileName != null && isApkLike(resolvedFileName)) {
                labels.add(getString(R.string.gopeed_action_install_apk));
                actions.add(() -> MPliteInstallerXBridge.installFile(this, f));
            } else if (isResolvedFile) {
                labels.add(getString(R.string.gopeed_action_open_file));
                actions.add(() -> openFileExternally(f));
                labels.add(getString(R.string.gopeed_action_share));
                actions.add(() -> shareFileExternally(f));
            }
            labels.add(getString(R.string.shared_entry_locate));
            actions.add(() -> locateInFileManager(resolvedPath));
        } else if (!TextUtils.isEmpty(item.getSaveDir())) {
            labels.add(getString(R.string.gopeed_action_locate_dir));
            actions.add(() -> locateInFileManager(item.getSaveDir()));
        }

        if (!TextUtils.isEmpty(item.getUrl())) {
            labels.add(getString(R.string.gopeed_action_copy_url));
            actions.add(() -> copyToClipboard(item.getUrl()));
            labels.add(getString(R.string.gopeed_tune_redownload_title));
            actions.add(() -> GopeedDialogs.showTuneRedownloadDialog(this, item));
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

    @Override
    public void showDeleteConfirmDialog(@NonNull GopeedModels.TaskItem item) {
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

    private void showBatchDeleteConfirmDialog(@NonNull List<String> taskIds) {
        if (taskIds.isEmpty()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        MaterialCheckBox deleteFileCheck = new MaterialCheckBox(this);
        deleteFileCheck.setText(R.string.gopeed_delete_local_file);
        deleteFileCheck.setChecked(false);
        box.addView(deleteFileCheck);

        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.gopeed_action_delete)
                .setMessage(getString(R.string.gopeed_batch_delete_confirm, taskIds.size()))
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.gopeed_action_delete, (d, w) -> {
                    boolean force = deleteFileCheck.isChecked();
                    runAction(() -> GopeedEngine.get().deleteTasksBatch(this, taskIds, force),
                            getString(R.string.gopeed_batch_deleted, taskIds.size()));
                    exitSelectionMode();
                }));
    }

    @Override
    public void locateInFileManager(@NonNull String path) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra("locatePath", path);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    @Override
    public void openFileExternally(@NonNull File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            String mime = guessMime(file.getName());
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(Intent.createChooser(intent, file.getName()));
        } catch (Throwable t) {
            showToast(safeMsg(t));
        }
    }

    @Override
    public void shareFileExternally(@NonNull File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            String mime = guessMime(file.getName());
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mime);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, file.getName()));
        } catch (Throwable t) {
            showToast(safeMsg(t));
        }
    }

    @NonNull
    private static String guessMime(@NonNull String name) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < name.length()) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (!TextUtils.isEmpty(mime)) return mime;
        }
        return "*/*";
    }

    @Override
    public void copyToClipboard(@NonNull String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("url", text));
            showToast(getString(R.string.gopeed_copied));
        }
    }

    @Override
    public void runAction(@NonNull ThrowingRunnable action, @Nullable String successMsg) {
        submitIo(() -> {
            try {
                action.run();
                mainHandler.post(() -> {
                    if (isUiDead()) return;
                    if (!TextUtils.isEmpty(successMsg)) {
                        showToast(successMsg);
                    }
                    refreshTasks(true);
                });
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (isUiDead()) return;
                    showToast(safeMsg(t));
                });
            }
        });
    }

    static boolean isApkLike(@NonNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".apk") || lower.endsWith(".apks")
                || lower.endsWith(".xapk") || lower.endsWith(".apkm");
    }

    private static int resolveFileIcon(@NonNull GopeedModels.TaskItem item) {
        String lower = item.getDisplayName().toLowerCase(Locale.ROOT);
        if (isApkLike(lower)) return R.drawable.apk_document_24px;
        if (item.isMultiFile()) return R.drawable.folder_24px;
        if (lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".avi")
                || lower.endsWith(".mov") || lower.endsWith(".webm") || lower.endsWith(".flv")) {
            return R.drawable.video_24px;
        }
        if (lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".wav")
                || lower.endsWith(".aac") || lower.endsWith(".ogg") || lower.endsWith(".m4a")) {
            return R.drawable.ic_ms_play_circle_24;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".bmp")) {
            return R.drawable.image_24px;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".7z") || lower.endsWith(".rar")
                || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".xz")
                || lower.endsWith(".iso")) {
            return R.drawable.archive_24px;
        }
        if (lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx")
                || lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt")
                || lower.endsWith(".pptx") || lower.endsWith(".epub") || lower.endsWith(".txt")) {
            return R.drawable.ic_office_doc_24px;
        }
        if (lower.endsWith(".json") || lower.endsWith(".xml") || lower.endsWith(".py")
                || lower.endsWith(".java") || lower.endsWith(".kt") || lower.endsWith(".js")
                || lower.endsWith(".sh") || lower.endsWith(".html")) {
            return R.drawable.code_24px;
        }
        return R.drawable.cloud_download_24px;
    }

    private static String safeMsg(@Nullable Throwable t) {
        if (t == null) return "Error";
        String m = t.getMessage();
        return TextUtils.isEmpty(m) ? t.getClass().getSimpleName() : m;
    }

    @Override
    public void showToast(@NonNull String msg) {
        MpFeedback.show(this, msg, fabAdd);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @NonNull
    static String formatEtaStatic(long remainingBytes, long speedBytesPerSec) {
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
        final int colorPrimary;
        final int colorError;
        final int colorErrorContainer;
        final int colorOnErrorContainer;
        final int colorPrimaryContainer;
        final int colorOnPrimaryContainer;
        final int colorSurfaceHigh;
        final int colorOnSurfaceVar;
        final int colorOutline;
        final int colorOutlineVar;

        TaskAdapter() {
            colorPrimary = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorPrimary, 0);
            colorError = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorError, 0);
            colorErrorContainer = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorErrorContainer, 0);
            colorOnErrorContainer = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorOnErrorContainer, 0);
            colorPrimaryContainer = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorPrimaryContainer, 0);
            colorOnPrimaryContainer = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorOnPrimaryContainer, 0);
            colorSurfaceHigh = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0);
            colorOnSurfaceVar = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0);
            colorOutline = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorOutline, 0);
            colorOutlineVar = MaterialColors.getColor(GopeedDownloaderActivity.this, com.google.android.material.R.attr.colorOutlineVariant, 0);
        }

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
                    String oOptName = (o.meta != null && o.meta.opts != null) ? o.meta.opts.name : null;
                    String nOptName = (n.meta != null && n.meta.opts != null) ? n.meta.opts.name : null;
                    String oResName = (o.meta != null && o.meta.res != null) ? o.meta.res.name : null;
                    String nResName = (n.meta != null && n.meta.res != null) ? n.meta.res.name : null;
                    String oOptPath = (o.meta != null && o.meta.opts != null) ? o.meta.opts.path : null;
                    String nOptPath = (n.meta != null && n.meta.opts != null) ? n.meta.opts.path : null;
                    return Objects.equals(o.status, n.status)
                            && Objects.equals(o.protocol, n.protocol)
                            && Objects.equals(oOptName, nOptName)
                            && Objects.equals(oResName, nResName)
                            && Objects.equals(oOptPath, nOptPath)
                            && Objects.equals(o.getDisplayName(), n.getDisplayName())
                            && o.getTotalSize() == n.getTotalSize()
                            && o.getDownloadedSize() == n.getDownloadedSize()
                            && o.getSpeed() == n.getSpeed()
                            && o.getUploadSpeed() == n.getUploadSpeed()
                            && o.getProgressPercent() == n.getProgressPercent()
                            && o.getConfiguredConnections() == n.getConfiguredConnections()
                            && Objects.equals(o.getErrorMessage(), n.getErrorMessage());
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
        final MaterialCardView card;
        final MaterialCheckBox checkBox;
        final ImageView icon;
        final TextView name;
        final TextView badgeProto;
        final TextView badgeStatus;
        final TextView meta;
        final ImageButton btnPrimary;
        final ImageButton btnMore;
        final LinearProgressIndicator progress;
        final TextView statusLeft;
        final TextView statusRight;

        TaskViewHolder(@NonNull View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.task_card);
            checkBox = itemView.findViewById(R.id.task_checkbox);
            icon = itemView.findViewById(R.id.task_icon);
            name = itemView.findViewById(R.id.task_name);
            badgeProto = itemView.findViewById(R.id.task_badge_proto);
            badgeStatus = itemView.findViewById(R.id.task_badge_status);
            meta = itemView.findViewById(R.id.task_meta);
            btnPrimary = itemView.findViewById(R.id.task_btn_primary);
            btnMore = itemView.findViewById(R.id.task_btn_more);
            progress = itemView.findViewById(R.id.task_progress);
            statusLeft = itemView.findViewById(R.id.task_status_left);
            statusRight = itemView.findViewById(R.id.task_status_right);
        }

        void bind(@NonNull GopeedModels.TaskItem item) {
            int colorPrimary = adapter.colorPrimary;
            int colorError = adapter.colorError;
            int colorErrorContainer = adapter.colorErrorContainer;
            int colorOnErrorContainer = adapter.colorOnErrorContainer;
            int colorPrimaryContainer = adapter.colorPrimaryContainer;
            int colorOnPrimaryContainer = adapter.colorOnPrimaryContainer;
            int colorSurfaceHigh = adapter.colorSurfaceHigh;
            int colorOnSurfaceVar = adapter.colorOnSurfaceVar;
            int colorOutline = adapter.colorOutline;
            int colorOutlineVar = adapter.colorOutlineVar;

            String displayName = item.getDisplayName();
            name.setText(displayName);
            icon.setImageResource(resolveFileIcon(item));

            boolean checked = selectionMode && selectedIds.contains(item.id);
            checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            checkBox.setOnCheckedChangeListener(null);
            checkBox.setChecked(checked);
            card.setStrokeColor(checked ? colorPrimary : colorOutlineVar);
            card.setStrokeWidth(checked ? dp(2) : dp(1));

            String proto = !TextUtils.isEmpty(item.protocol)
                    ? item.protocol.toUpperCase(Locale.ROOT)
                    : "HTTP";
            int cfgConn = item.getConfiguredConnections();
            if (!item.isBitTorrent() && cfgConn > 0) {
                badgeProto.setText(proto + " · " + cfgConn + "T");
            } else {
                badgeProto.setText(proto);
            }

            long total = item.getTotalSize();
            long downloaded = item.getDownloadedSize();
            String dlStr = Formatter.formatShortFileSize(GopeedDownloaderActivity.this, downloaded);
            String totalStr = total > 0
                    ? Formatter.formatShortFileSize(GopeedDownloaderActivity.this, total)
                    : getString(R.string.gopeed_unknown_size);
            String multiSuffix = item.isMultiFile() ? (" · " + item.getSelectedFileCount() + "F") : "";
            meta.setText(dlStr + " / " + totalStr + multiSuffix);

            int percent = item.getProgressPercent();
            String extractStatus = (item.progress != null && item.progress.extractStatus != null)
                    ? item.progress.extractStatus.trim() : "";
            boolean isExtracting = "extracting".equalsIgnoreCase(extractStatus)
                    || "running".equalsIgnoreCase(extractStatus);
            boolean isExtractError = "error".equalsIgnoreCase(extractStatus)
                    || "failed".equalsIgnoreCase(extractStatus);
            int extractProgress = item.progress != null ? item.progress.extractProgress : 0;

            if (isExtracting) {
                progress.setVisibility(View.VISIBLE);
                progress.setIndicatorColor(colorPrimary);
                if (extractProgress > 0) {
                    progress.setIndeterminate(false);
                    progress.setProgressCompat(Math.min(100, extractProgress), false);
                } else if (!progress.isIndeterminate()) {
                    progress.setVisibility(View.INVISIBLE);
                    progress.setIndeterminate(true);
                    progress.setVisibility(View.VISIBLE);
                }
                badgeStatus.setText(R.string.op_extracting);
                badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorPrimaryContainer));
                badgeStatus.setTextColor(colorOnPrimaryContainer);
                statusLeft.setText(getString(R.string.extracting, displayName));
                statusRight.setText(extractProgress > 0 ? (Math.min(100, extractProgress) + "%") : "");
                statusRight.setTextColor(colorPrimary);
                btnPrimary.setImageResource(R.drawable.folder_24px);
                btnPrimary.setOnClickListener(v -> {
                    String dir = item.getSaveDir();
                    if (!TextUtils.isEmpty(dir)) {
                        locateInFileManager(dir);
                    }
                });
            } else if (item.isDone()) {
                if (isExtractError) {
                    progress.setVisibility(View.VISIBLE);
                    progress.setIndeterminate(false);
                    progress.setProgressCompat(100, false);
                    progress.setIndicatorColor(colorError);
                    badgeStatus.setText(R.string.gopeed_status_error);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorErrorContainer));
                    badgeStatus.setTextColor(colorOnErrorContainer);
                    statusLeft.setText(getString(R.string.op_extracting) + " · " + getString(R.string.gopeed_status_error));
                } else {
                    progress.setVisibility(View.GONE);
                    badgeStatus.setText(R.string.gopeed_status_done);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorPrimaryContainer));
                    badgeStatus.setTextColor(colorOnPrimaryContainer);
                    statusLeft.setText(item.getSaveDir() != null ? item.getSaveDir() : getString(R.string.gopeed_status_done));
                }
                statusRight.setText(total > 0 ? totalStr : dlStr);
                statusRight.setTextColor(isExtractError ? colorError : colorPrimary);
                btnPrimary.setImageResource(isApkLike(displayName)
                        ? R.drawable.baseline_open_in_new_24
                        : R.drawable.folder_24px);
                btnPrimary.setOnClickListener(v -> submitIo(() -> {
                    String path = item.getResolvedFilePath();
                    boolean isApkFile = false;
                    File targetFile = null;
                    if (!TextUtils.isEmpty(path)) {
                        targetFile = new File(path);
                        isApkFile = targetFile.isFile() && isApkLike(targetFile.getName());
                    }
                    final String finalPath = path;
                    final boolean finalIsApkFile = isApkFile;
                    final File finalTargetFile = targetFile;
                    mainHandler.post(() -> {
                        if (isUiDead() || TextUtils.isEmpty(finalPath)) return;
                        if (finalIsApkFile && finalTargetFile != null) {
                            MPliteInstallerXBridge.installFile(GopeedDownloaderActivity.this, finalTargetFile);
                        } else {
                            locateInFileManager(finalPath);
                        }
                    });
                }));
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
                    progress.setIndicatorColor(colorPrimary);
                    badgeStatus.setText(R.string.gopeed_status_downloading);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorPrimaryContainer));
                    badgeStatus.setTextColor(colorOnPrimaryContainer);

                    long speed = item.getSpeed();
                    long ulSpeed = item.getUploadSpeed();
                    String speedStr = "↓ " + Formatter.formatShortFileSize(GopeedDownloaderActivity.this, speed) + "/s";
                    if (ulSpeed > 0L) {
                        speedStr += " ↑ " + Formatter.formatShortFileSize(GopeedDownloaderActivity.this, ulSpeed) + "/s";
                    }
                    String eta = formatEtaStatic(Math.max(0L, total - downloaded), speed);
                    statusLeft.setText(TextUtils.isEmpty(eta)
                            ? getString(R.string.gopeed_status_downloading)
                            : getString(R.string.gopeed_status_eta, eta));
                    statusRight.setText(percent >= 0 ? (speedStr + " · " + percent + "%") : speedStr);
                    statusRight.setTextColor(colorPrimary);
                    btnPrimary.setImageResource(R.drawable.pause_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().pauseTask(GopeedDownloaderActivity.this, item.id), null));
                } else if (item.isError()) {
                    progress.setIndicatorColor(colorError);
                    badgeStatus.setText(R.string.gopeed_status_error);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorErrorContainer));
                    badgeStatus.setTextColor(colorOnErrorContainer);

                    String err = item.getErrorMessage();
                    statusLeft.setText(TextUtils.isEmpty(err)
                            ? getString(R.string.gopeed_status_error)
                            : getString(R.string.gopeed_status_error_detail, err));
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    statusRight.setTextColor(colorError);
                    btnPrimary.setImageResource(R.drawable.baseline_refresh_24);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().continueTask(GopeedDownloaderActivity.this, item.id), null));
                } else if (item.isPaused()) {
                    progress.setIndicatorColor(colorOutline);
                    badgeStatus.setText(R.string.gopeed_status_paused);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorSurfaceHigh));
                    badgeStatus.setTextColor(colorOnSurfaceVar);

                    statusLeft.setText(R.string.gopeed_status_paused);
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    statusRight.setTextColor(colorOnSurfaceVar);
                    btnPrimary.setImageResource(R.drawable.play_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().continueTask(GopeedDownloaderActivity.this, item.id), null));
                } else {
                    progress.setIndicatorColor(colorOutline);
                    badgeStatus.setText(R.string.gopeed_status_waiting);
                    badgeStatus.setBackgroundTintList(ColorStateList.valueOf(colorSurfaceHigh));
                    badgeStatus.setTextColor(colorOnSurfaceVar);

                    statusLeft.setText(R.string.gopeed_status_waiting);
                    statusRight.setText(percent >= 0 ? (percent + "%") : "");
                    statusRight.setTextColor(colorOnSurfaceVar);
                    btnPrimary.setImageResource(R.drawable.pause_24px);
                    btnPrimary.setOnClickListener(v ->
                            runAction(() -> GopeedEngine.get().pauseTask(GopeedDownloaderActivity.this, item.id), null));
                }
            }

            btnMore.setOnClickListener(v -> showTaskActionsDialog(item));

            View.OnClickListener toggleSelect = v -> {
                if (selectedIds.contains(item.id)) {
                    selectedIds.remove(item.id);
                } else {
                    selectedIds.add(item.id);
                }
                updateSelectionUi();
                int pos = getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION && adapter != null) {
                    adapter.notifyItemChanged(pos);
                }
            };

            checkBox.setOnClickListener(toggleSelect);
            itemView.setOnClickListener(v -> {
                if (selectionMode) {
                    toggleSelect.onClick(v);
                } else {
                    GopeedDialogs.showTaskDetailDialog(GopeedDownloaderActivity.this, item);
                }
            });
            itemView.setOnLongClickListener(v -> {
                if (!selectionMode) {
                    enterSelectionMode(item.id);
                    return true;
                }
                return false;
            });
        }
    }
}
