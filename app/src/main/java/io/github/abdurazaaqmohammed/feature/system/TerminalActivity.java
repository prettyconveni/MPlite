package io.github.abdurazaaqmohammed.feature.system;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.ActionMenuView;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.system.shell.TerminalKeyMapper;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.privilege.api.ShellSession;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.util.text.ShellQuote;

/**
 * Full-featured embedded PTY terminal emulator & {@code .sh} script runner for MPlite.
 *
 * <p>Upgrades over the legacy implementation:
 * <ul>
 *   <li>Unified Termux PTY {@link TerminalView} for both interactive shells and {@code .sh} scripts
 *       (full ANSI 256/truecolor, progress bar {@code \r}, clear screen, interactive menus/TUI).</li>
 *   <li>Multi-session tab bar (add standard / Root tabs, switch seamlessly, live status dots).</li>
 *   <li>5 built-in color schemes, customizable cursor style, persistent font size + pinch zoom,
 *       keep-screen-on toggle, and save-transcript-to-file.</li>
 *   <li>Rich {@code .sh} execution: UTF-8 BOM + CRLF auto-sanitization, Root {@code nsenter} mount
 *       namespace support, Shizuku streaming channel, interpreter selection, CLI args, custom env,
 *       optional stay-in-shell after completion, elapsed timer, exit-code badge, and one-tap re-run.</li>
 *   <li>Scrollable 2-row 24-key professional extra keys bar + collapsible command input bar with
 *       input history and back-press protection while sessions are running.</li>
 * </ul>
 */
public class TerminalActivity extends BaseActivity implements TerminalSessionClient, TerminalViewClient {

    public static final String EXTRA_INITIAL_COMMAND = "initial_command";
    public static final String EXTRA_SCRIPT_PATH = "script_path";
    public static final String EXTRA_SCRIPT_NAME = "script_name";
    public static final String EXTRA_WORKING_DIR = "working_dir";
    public static final String EXTRA_RUN_AS_ROOT = "run_as_root";
    public static final String EXTRA_EXEC_MODE = "exec_mode";
    public static final String EXTRA_INTERPRETER = "interpreter";
    public static final String EXTRA_SCRIPT_ARGS = "script_args";
    public static final String EXTRA_SCRIPT_ENV = "script_env";
    public static final String EXTRA_KEEP_SHELL = "keep_shell";

    private static final int MENU_RERUN = 10;
    private static final int MENU_NEW_TAB = 11;
    private static final int MENU_SETTINGS = 12;
    private static final int MENU_CLEAR = 1;
    private static final int MENU_COPY_ALL = 2;
    private static final int MENU_PASTE = 3;
    private static final int MENU_TOGGLE_IME = 4;
    private static final int MENU_SAVE_LOG = 6;
    private static final int MENU_EXIT = 5;

    private static final class SessionTab {
        final int id;
        String title;
        final String mode; // root, shizuku, standard
        final boolean isScript;
        @Nullable final String scriptPath;
        @Nullable final String scriptName;
        final String workingDir;
        @Nullable final String initialCommand;
        final String interpreter;
        final String scriptArgs;
        final String scriptEnv;
        final boolean keepShell;

        TerminalSession session;
        @Nullable Process shizukuProcess;
        @Nullable OutputStream shizukuStdin;
        long startTimeMs;
        long endTimeMs;
        boolean finished;
        int exitCode;

        SessionTab(int id, String title, String mode, boolean isScript,
                   @Nullable String scriptPath, @Nullable String scriptName,
                   String workingDir, @Nullable String initialCommand,
                   String interpreter, String scriptArgs, String scriptEnv, boolean keepShell) {
            this.id = id;
            this.title = title;
            this.mode = mode;
            this.isScript = isScript;
            this.scriptPath = scriptPath;
            this.scriptName = scriptName;
            this.workingDir = workingDir;
            this.initialCommand = initialCommand;
            this.interpreter = interpreter;
            this.scriptArgs = scriptArgs;
            this.scriptEnv = scriptEnv;
            this.keepShell = keepShell;
            this.startTimeMs = System.currentTimeMillis();
        }
    }

    private final List<SessionTab> tabs = new ArrayList<>();
    private int activeTabIndex = -1;
    private int nextTabId = 1;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService shizukuExecutor = Executors.newCachedThreadPool();

    private TerminalPrefs.ThemeSpec currentTheme;
    private float currentTextSizeSp;
    private int currentCursorStyle;
    private boolean showExtraKeys;
    private boolean showInputBar;
    private boolean keepScreenOn;

    private LinearLayout rootLayout;
    private Toolbar toolbar;
    private LinearLayout headerSubBar;
    private HorizontalScrollView tabStripScroll;
    private LinearLayout tabStripContainer;
    private LinearLayout statusStrip;
    private View statusSpacer;
    private TextView modeBadgeTv;
    private TextView timerTv;
    private TextView exitBadgeTv;
    private MaterialButton sessionActionBtn;
    private MaterialButton toggleInputBtn;
    private MaterialButton toggleKeysBtn;
    private FrameLayout terminalContainer;
    private TerminalView terminalView;
    private View divider1;
    private View inputBarView;
    private View extraKeysView;

    private EditText cmdInput;
    private MaterialButton inputHistoryBtn;
    private MaterialButton inputSendBtn;
    private MaterialButton inputEnterBtn;
    private final List<MaterialButton> extraKeyButtons = new ArrayList<>();
    private MaterialButton ctrlBtn;
    private MaterialButton altBtn;
    private boolean ctrlDown = false;
    private boolean altDown = false;
    private final List<String> inputHistory = new ArrayList<>();
    private int inputHistoryIdx = -1;

    private final Runnable timerTickRunnable = new Runnable() {
        @Override
        public void run() {
            updateStatusStrip();
            if (!isFinishing() && !isDestroyed()) {
                mainHandler.postDelayed(this, 1000L);
            }
        }
    };

    @Override
    protected void onThemeChanged() {
        // Keep active PTY sessions alive across host theme updates.
        ThemeRegistry.applyInPlace(this);
        if (TerminalPrefs.isFollowAppTheme(this)) {
            currentTheme = TerminalPrefs.getTheme(this);
        }
        applyThemeChrome();
    }

    @Override
    protected boolean themeAppliesSystemBars() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);

        currentTheme = TerminalPrefs.getTheme(this);
        currentTextSizeSp = TerminalPrefs.getFontSizeSp(this);
        currentCursorStyle = TerminalPrefs.getCursorStyle(this);
        showExtraKeys = TerminalPrefs.isShowExtraKeys(this);
        keepScreenOn = TerminalPrefs.isKeepScreenOn(this);

        Intent intent = getIntent();
        String scriptPath = intent != null ? intent.getStringExtra(EXTRA_SCRIPT_PATH) : null;
        boolean initialIsScript = !TextUtils.isEmpty(scriptPath);
        showInputBar = initialIsScript || TerminalPrefs.isShowInputBarInTerminal(this);

        applyKeepScreenOn();
        TerminalColors.COLOR_SCHEME.updateWith(currentTheme.toTermuxProperties());

        buildUi();
        applyThemeChrome();
        setupInsetsHandling();
        setupBackPressGuard();

        SessionTab firstTab = createTabFromIntent(intent);
        tabs.add(firstTab);
        selectTab(0);
        mainHandler.postDelayed(timerTickRunnable, 1000L);
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);

        // 1. Toolbar
        toolbar = new Toolbar(this);
        toolbar.setTitle(getString(R.string.terminal_title));
        toolbar.setSubtitle(getString(R.string.terminal_subtitle));
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        rootLayout.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Responsive Header Sub-Bar (Tab Strip + Status Strip merge horizontally on landscape/tablet)
        headerSubBar = new LinearLayout(this);
        headerSubBar.setOrientation(LinearLayout.VERTICAL);

        tabStripScroll = new HorizontalScrollView(this);
        tabStripScroll.setHorizontalScrollBarEnabled(false);
        tabStripContainer = new LinearLayout(this);
        tabStripContainer.setOrientation(LinearLayout.HORIZONTAL);
        tabStripContainer.setGravity(Gravity.CENTER_VERTICAL);
        int tabPadH = (int) (8 * d);
        int tabPadV = (int) (4 * d);
        tabStripContainer.setPadding(tabPadH, tabPadV, tabPadH, tabPadV);
        tabStripScroll.addView(tabStripContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        headerSubBar.addView(tabStripScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Status & Quick Control Strip
        statusStrip = new LinearLayout(this);
        statusStrip.setOrientation(LinearLayout.HORIZONTAL);
        statusStrip.setGravity(Gravity.CENTER_VERTICAL);
        statusStrip.setPadding((int) (10 * d), (int) (4 * d), (int) (8 * d), (int) (4 * d));

        modeBadgeTv = createPillBadge("SH", d);
        statusStrip.addView(modeBadgeTv);

        exitBadgeTv = createPillBadge(getString(R.string.shell_exit_running), d);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ebLp.setMarginStart((int) (6 * d));
        statusStrip.addView(exitBadgeTv, ebLp);

        timerTv = new TextView(this);
        timerTv.setTypeface(Typeface.MONOSPACE);
        timerTv.setTextSize(11f);
        timerTv.setText("00:00");
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.setMarginStart((int) (8 * d));
        statusStrip.addView(timerTv, tLp);

        statusSpacer = new View(this);
        statusStrip.addView(statusSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        sessionActionBtn = createStripActionButton(getString(R.string.terminal_interrupt), d, v -> {
            SessionTab cur = activeTab();
            if (cur == null || !cur.finished) {
                writeControlByte((byte) 3);
            } else {
                rerunActiveTab();
            }
        });
        statusStrip.addView(sessionActionBtn);

        toggleInputBtn = createStripActionButton(getString(R.string.terminal_bar_cmd), d, v -> {
            showInputBar = !showInputBar;
            SessionTab cur = activeTab();
            if (cur == null || !cur.isScript) {
                TerminalPrefs.setShowInputBarInTerminal(this, showInputBar);
            }
            applyBarVisibility();
        });
        statusStrip.addView(toggleInputBtn);

        toggleKeysBtn = createStripActionButton(getString(R.string.terminal_bar_keys), d, v -> {
            showExtraKeys = !showExtraKeys;
            TerminalPrefs.setShowExtraKeys(this, showExtraKeys);
            applyBarVisibility();
        });
        statusStrip.addView(toggleKeysBtn);

        headerSubBar.addView(statusStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootLayout.addView(headerSubBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 4. Unified PTY TerminalView
        terminalContainer = new FrameLayout(this);
        int padH = (int) (4 * d);
        int padV = (int) (2 * d);
        terminalContainer.setPadding(padH, padV, padH, padV);

        terminalView = new TerminalView(this, null);
        applyFontSize();
        terminalView.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));
        terminalView.setTerminalViewClient(this);
        terminalView.setKeepScreenOn(keepScreenOn);
        terminalContainer.addView(terminalView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rootLayout.addView(terminalContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        divider1 = new View(this);
        rootLayout.addView(divider1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) d)));

        // 5. Collapsible Command Input Bar
        inputBarView = buildInputBar();
        rootLayout.addView(inputBarView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 6. Collapsible Scrollable 2-row Extra Keys Bar
        extraKeysView = buildExtraKeysBar();
        rootLayout.addView(extraKeysView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(rootLayout);
        applyResponsiveChromeLayout();
        applyBarVisibility();
    }

    private TextView createPillBadge(String text, float d) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding((int) (7 * d), (int) (2 * d), (int) (7 * d), (int) (2 * d));
        return tv;
    }

    private MaterialButton createStripActionButton(String label, float d, View.OnClickListener listener) {
        MaterialButton btn = new MaterialButton(this);
        btn.setText(label);
        btn.setTextSize(11f);
        btn.setAllCaps(false);
        btn.setInsetTop(0);
        btn.setInsetBottom(0);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight((int) (26 * d));
        btn.setMinimumHeight((int) (26 * d));
        btn.setPadding((int) (8 * d), (int) (2 * d), (int) (8 * d), (int) (2 * d));
        btn.setCornerRadius((int) (8 * d));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart((int) (4 * d));
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    private void applyBarVisibility() {
        if (inputBarView != null) {
            inputBarView.setVisibility(showInputBar ? View.VISIBLE : View.GONE);
        }
        if (extraKeysView != null) {
            extraKeysView.setVisibility(showExtraKeys ? View.VISIBLE : View.GONE);
        }
        if (toggleInputBtn != null && currentTheme != null) {
            styleThemedButton(toggleInputBtn,
                    showInputBar ? currentTheme.accent : currentTheme.surfaceVariant,
                    showInputBar ? currentTheme.onAccent : currentTheme.fg,
                    showInputBar ? currentTheme.accent : currentTheme.divider,
                    1);
        }
        if (toggleKeysBtn != null && currentTheme != null) {
            styleThemedButton(toggleKeysBtn,
                    showExtraKeys ? currentTheme.accent : currentTheme.surfaceVariant,
                    showExtraKeys ? currentTheme.onAccent : currentTheme.fg,
                    showExtraKeys ? currentTheme.accent : currentTheme.divider,
                    1);
        }
    }

    private void styleThemedButton(@NonNull MaterialButton btn, int bgColor, int fgColor, int strokeColor, int strokeDp) {
        float d = getResources().getDisplayMetrics().density;
        btn.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        btn.setTextColor(fgColor);
        btn.setStrokeColor(ColorStateList.valueOf(strokeColor));
        btn.setStrokeWidth(strokeDp > 0 ? Math.max(1, Math.round(strokeDp * d)) : 0);
    }

    private void applyFontSize() {
        if (terminalView == null) return;
        int px = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, currentTextSizeSp, getResources().getDisplayMetrics()));
        terminalView.setTextSize(Math.max(12, px));
    }

    private void applyKeepScreenOn() {
        if (keepScreenOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if (terminalView != null) {
            terminalView.setKeepScreenOn(keepScreenOn);
        }
    }

    private void applyToolbarChrome() {
        if (toolbar == null || currentTheme == null) return;
        toolbar.setBackgroundColor(currentTheme.surface);
        toolbar.setTitleTextColor(currentTheme.fg);
        toolbar.setSubtitleTextColor(currentTheme.fgMuted);
        boolean appDark = ThemeRegistry.isDarkTheme(this);
        int popupThemeRes = (currentTheme.followsAppTheme || currentTheme.lightStatusBar != appDark)
                ? R.style.AppTheme_PopupOverlay
                : (currentTheme.lightStatusBar
                        ? R.style.ThemeOverlay_MPManager_TerminalPopup_Light
                        : R.style.ThemeOverlay_MPManager_TerminalPopup_Dark);
        toolbar.setPopupTheme(popupThemeRes);

        Drawable navIcon = toolbar.getNavigationIcon();
        if (navIcon != null) {
            Drawable wrapped = DrawableCompat.wrap(navIcon).mutate();
            DrawableCompat.setTint(wrapped, currentTheme.fg);
            toolbar.setNavigationIcon(wrapped);
        }
        Drawable overflowIcon = toolbar.getOverflowIcon();
        if (overflowIcon != null) {
            Drawable wrapped = DrawableCompat.wrap(overflowIcon).mutate();
            DrawableCompat.setTint(wrapped, currentTheme.fg);
            toolbar.setOverflowIcon(wrapped);
        }

        for (int i = 0; i < toolbar.getChildCount(); i++) {
            View child = toolbar.getChildAt(i);
            if (child instanceof ActionMenuView menuView) {
                for (int j = 0; j < menuView.getChildCount(); j++) {
                    View itemView = menuView.getChildAt(j);
                    if (itemView instanceof TextView tv) {
                        tv.setTextColor(currentTheme.fg);
                        Drawable[] drawables = tv.getCompoundDrawablesRelative();
                        boolean changed = false;
                        for (int k = 0; k < drawables.length; k++) {
                            if (drawables[k] != null) {
                                drawables[k] = DrawableCompat.wrap(drawables[k]).mutate();
                                DrawableCompat.setTint(drawables[k], currentTheme.fg);
                                changed = true;
                            }
                        }
                        if (changed) {
                            tv.setCompoundDrawablesRelative(drawables[0], drawables[1], drawables[2], drawables[3]);
                        }
                    }
                }
            }
        }
    }

    private CharSequence tintedActionTitle(int resId) {
        String text = getString(resId);
        if (currentTheme == null) return text;
        SpannableString span = new SpannableString(text);
        span.setSpan(new ForegroundColorSpan(currentTheme.fg), 0, span.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private void applyResponsiveChromeLayout() {
        float d = getResources().getDisplayMetrics().density;
        Configuration cfg = getResources().getConfiguration();
        boolean compact = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || cfg.screenWidthDp >= 600;

        if (toolbar != null) {
            toolbar.setMinimumHeight((int) ((compact ? 44 : 52) * d));
        }
        if (headerSubBar != null && tabStripScroll != null && statusStrip != null) {
            if (compact) {
                headerSubBar.setOrientation(LinearLayout.HORIZONTAL);
                headerSubBar.setGravity(Gravity.CENTER_VERTICAL);
                tabStripScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                statusStrip.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                statusStrip.setPadding((int) (6 * d), (int) (2 * d), (int) (8 * d), (int) (2 * d));
                if (statusSpacer != null) statusSpacer.setVisibility(View.GONE);
            } else {
                headerSubBar.setOrientation(LinearLayout.VERTICAL);
                headerSubBar.setGravity(Gravity.START);
                tabStripScroll.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                statusStrip.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                statusStrip.setPadding((int) (10 * d), (int) (3 * d), (int) (8 * d), (int) (3 * d));
                if (statusSpacer != null) statusSpacer.setVisibility(View.VISIBLE);
            }
        }
        if (sessionActionBtn != null && sessionActionBtn.getLayoutParams() instanceof LinearLayout.LayoutParams lp) {
            lp.setMarginStart((int) ((compact ? 8 : 4) * d));
            sessionActionBtn.setLayoutParams(lp);
        }
        int keyMinH = (int) ((compact ? 29 : 33) * d);
        for (MaterialButton btn : extraKeyButtons) {
            btn.setMinimumHeight(keyMinH);
            btn.setMinHeight(keyMinH);
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyResponsiveChromeLayout();
        if (toolbar != null) {
            toolbar.post(this::applyToolbarChrome);
        }
    }

    private void applyThemeChrome() {
        if (currentTheme == null) return;
        TerminalColors.COLOR_SCHEME.updateWith(currentTheme.toTermuxProperties());
        for (SessionTab tab : tabs) {
            if (tab.session != null && tab.session.getEmulator() != null) {
                tab.session.getEmulator().mColors.reset();
            }
        }

        getWindow().getDecorView().setBackgroundColor(currentTheme.bg);
        ThemeRegistry.applyCustomSystemBars(this, currentTheme.surface, currentTheme.surface, currentTheme.lightStatusBar);

        if (rootLayout != null) rootLayout.setBackgroundColor(currentTheme.bg);
        View contentView = getWindow().getDecorView().findViewById(android.R.id.content);
        if (contentView != null) contentView.setBackgroundColor(currentTheme.bg);

        applyToolbarChrome();
        if (toolbar != null) {
            toolbar.post(this::applyToolbarChrome);
        }
        if (headerSubBar != null) headerSubBar.setBackgroundColor(currentTheme.surface);
        if (tabStripScroll != null) tabStripScroll.setBackgroundColor(currentTheme.surface);
        if (statusStrip != null) statusStrip.setBackgroundColor(currentTheme.surface);
        if (timerTv != null) timerTv.setTextColor(currentTheme.fgMuted);
        if (terminalContainer != null) terminalContainer.setBackgroundColor(currentTheme.bg);
        if (divider1 != null) divider1.setBackgroundColor(currentTheme.divider);
        if (inputBarView != null) inputBarView.setBackgroundColor(currentTheme.surface);
        if (extraKeysView != null) extraKeysView.setBackgroundColor(currentTheme.surface);
        if (cmdInput != null) {
            cmdInput.setTextColor(currentTheme.fg);
            cmdInput.setHintTextColor(currentTheme.fgMuted);
            GradientDrawable inputBg = new GradientDrawable();
            inputBg.setColor(currentTheme.bg);
            inputBg.setCornerRadius(8 * getResources().getDisplayMetrics().density);
            inputBg.setStroke(Math.max(1, (int) getResources().getDisplayMetrics().density), currentTheme.divider);
            cmdInput.setBackground(inputBg);
        }
        if (inputHistoryBtn != null) {
            styleThemedButton(inputHistoryBtn, currentTheme.surfaceVariant, currentTheme.fg, currentTheme.divider, 1);
        }
        if (inputEnterBtn != null) {
            styleThemedButton(inputEnterBtn, currentTheme.surfaceVariant, currentTheme.fg, currentTheme.divider, 1);
        }
        if (inputSendBtn != null) {
            styleThemedButton(inputSendBtn, currentTheme.accent, currentTheme.onAccent, currentTheme.accent, 0);
        }
        for (MaterialButton btn : extraKeyButtons) {
            if (btn == ctrlBtn) {
                updateKeyToggleState(ctrlBtn, ctrlDown);
            } else if (btn == altBtn) {
                updateKeyToggleState(altBtn, altDown);
            } else {
                styleThemedButton(btn, currentTheme.surfaceVariant, currentTheme.fg, currentTheme.divider, 1);
            }
        }

        applyResponsiveChromeLayout();
        applyBarVisibility();
        rebuildTabStrip();
        updateStatusStrip();
        invalidateOptionsMenu();
        if (terminalView != null) {
            terminalView.onScreenUpdated();
            terminalView.invalidate();
        }
    }

    private void setupInsetsHandling() {
        float density = getResources().getDisplayMetrics().density;
        View contentView = getWindow().getDecorView().findViewById(android.R.id.content);
        final View insetTarget = contentView != null ? contentView : rootLayout;
        if (contentView != null) {
            rootLayout.setPadding(0, 0, 0, 0);
        }
        ViewCompat.setOnApplyWindowInsetsListener(insetTarget, (v, windowInsets) -> {
            applySafeInsets(v, windowInsets);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.setWindowInsetsAnimationCallback(insetTarget, new WindowInsetsAnimationCompat.Callback(
                WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_STOP) {
            @NonNull
            @Override
            public WindowInsetsCompat onProgress(@NonNull WindowInsetsCompat insets,
                                                 @NonNull List<WindowInsetsAnimationCompat> runningAnimations) {
                applySafeInsets(insetTarget, insets);
                return insets;
            }
        });
        insetTarget.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            private int lastBottomPad = -1;

            @Override
            public void onGlobalLayout() {
                WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(insetTarget);
                if (rootInsets != null) {
                    lastBottomPad = applySafeInsets(insetTarget, rootInsets);
                    return;
                }
                int[] loc = new int[2];
                insetTarget.getLocationInWindow(loc);
                Rect r = new Rect();
                insetTarget.getWindowVisibleDisplayFrame(r);
                int overlap = (loc[1] + insetTarget.getHeight()) - r.bottom;
                if (overlap > (int) (100 * density)) {
                    if (lastBottomPad != overlap) {
                        lastBottomPad = overlap;
                        insetTarget.setPadding(insetTarget.getPaddingLeft(), insetTarget.getPaddingTop(),
                                insetTarget.getPaddingRight(), overlap);
                    }
                } else if (lastBottomPad > 0) {
                    lastBottomPad = 0;
                    ViewCompat.requestApplyInsets(insetTarget);
                }
            }
        });
        ViewCompat.requestApplyInsets(insetTarget);
    }

    private int applySafeInsets(View insetTarget, WindowInsetsCompat windowInsets) {
        Insets sys = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
        View decor = getWindow().getDecorView();
        int decorH = decor.getHeight();
        int[] loc = new int[2];
        insetTarget.getLocationInWindow(loc);
        int topPad = Math.max(0, sys.top - loc[1]);
        int targetBottom = loc[1] + insetTarget.getHeight();
        int bottomPad;
        if (decorH > 0 && targetBottom > 0) {
            int sysOverlap = Math.max(0, targetBottom - (decorH - sys.bottom));
            int imeOverlap = ime.bottom > 0 ? Math.max(0, targetBottom - (decorH - ime.bottom)) : 0;
            bottomPad = Math.max(sysOverlap, imeOverlap);
        } else {
            bottomPad = Math.max(sys.bottom, ime.bottom);
        }
        if (insetTarget.getPaddingLeft() != sys.left
                || insetTarget.getPaddingTop() != topPad
                || insetTarget.getPaddingRight() != sys.right
                || insetTarget.getPaddingBottom() != bottomPad) {
            insetTarget.setPadding(sys.left, topPad, sys.right, bottomPad);
        }
        Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        ThemeRegistry.updateSystemBarScrimInsets(this, bars.top, ime.bottom > 0 ? 0 : bars.bottom);
        return bottomPad;
    }

    private void setupBackPressGuard() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (hasRunningSessions()) {
                    MaterialAlertDialogBuilder b = BaseDialog.builder(TerminalActivity.this)
                            .setTitle(R.string.terminal_exit_running_title)
                            .setMessage(R.string.terminal_exit_running_msg)
                            .setPositiveButton(R.string.exit, (d, w) -> finish())
                            .setNegativeButton(android.R.string.cancel, null);
                    DialogUtil.showHorizontal(b);
                } else {
                    finish();
                }
            }
        });
    }

    private boolean hasRunningSessions() {
        for (SessionTab tab : tabs) {
            if (!tab.finished) {
                if (tab.shizukuProcess != null && isProcessAlive(tab.shizukuProcess)) return true;
                if (tab.session != null && tab.session.isRunning()) return true;
            }
        }
        return false;
    }

    private static boolean isProcessAlive(Process p) {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    private View buildInputBar() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) (6 * d), (int) (4 * d), (int) (6 * d), (int) (4 * d));

        cmdInput = new EditText(this);
        cmdInput.setHint(R.string.terminal_input_hint);
        cmdInput.setTextSize(13f);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        cmdInput.setPadding((int) (8 * d), (int) (6 * d), (int) (8 * d), (int) (6 * d));

        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        inputLp.setMarginEnd((int) (4 * d));
        bar.addView(cmdInput, inputLp);

        int btnBg = currentTheme != null ? currentTheme.surfaceVariant : 0xFF282A31;
        int btnFg = currentTheme != null ? currentTheme.fg : 0xFFE6E8F0;
        int accentBg = currentTheme != null ? currentTheme.accent : 0xFFB2C5FF;
        int onAccentFg = currentTheme != null ? currentTheme.onAccent : TerminalPrefs.ThemeSpec.contrastOn(accentBg);
        inputHistoryBtn = createBarButton("\u2191", btnBg, btnFg, 40, 15f, v -> browseInputHistory(-1));
        bar.addView(inputHistoryBtn);
        inputSendBtn = createBarButton(getString(R.string.terminal_send), accentBg, onAccentFg, 52, 12f, v -> sendCurrentInput());
        bar.addView(inputSendBtn);
        inputEnterBtn = createBarButton("\u21B5", btnBg, btnFg, 40, 15f, v -> writeToActiveSession("\r"));
        bar.addView(inputEnterBtn);

        cmdInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                sendCurrentInput();
                return true;
            }
            return false;
        });
        return bar;
    }

    private void browseInputHistory(int delta) {
        if (inputHistory.isEmpty() || cmdInput == null) return;
        if (inputHistoryIdx < 0) {
            inputHistoryIdx = inputHistory.size() - 1;
        } else {
            inputHistoryIdx = Math.max(0, Math.min(inputHistory.size() - 1, inputHistoryIdx + delta));
        }
        String h = inputHistory.get(inputHistoryIdx);
        cmdInput.setText(h);
        cmdInput.setSelection(h.length());
    }

    private void sendCurrentInput() {
        if (cmdInput == null) return;
        String text = cmdInput.getText().toString();
        if (!text.isEmpty() && (inputHistory.isEmpty() || !text.equals(inputHistory.get(inputHistory.size() - 1)))) {
            inputHistory.add(text);
            if (inputHistory.size() > 50) inputHistory.remove(0);
        }
        inputHistoryIdx = -1;
        writeToActiveSession(text + "\r");
        cmdInput.setText("");
    }

    private MaterialButton createBarButton(String text, int bgColor, int fgColor, int minWidthDp, float textSizeSp, View.OnClickListener listener) {
        float d = getResources().getDisplayMetrics().density;
        MaterialButton btn = new MaterialButton(this);
        btn.setText(text);
        btn.setTextSize(textSizeSp);
        btn.setAllCaps(false);
        btn.setGravity(Gravity.CENTER);
        btn.setIncludeFontPadding(false);
        btn.setTextColor(fgColor);
        btn.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        btn.setCornerRadius((int) (8 * d));
        btn.setInsetTop(0);
        btn.setInsetBottom(0);
        btn.setPadding((int) (10 * d), (int) (4 * d), (int) (10 * d), (int) (4 * d));
        btn.setMinimumWidth((int) (minWidthDp * d));
        btn.setMinWidth((int) (minWidthDp * d));
        btn.setMinimumHeight((int) (34 * d));
        btn.setMinHeight((int) (34 * d));
        btn.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins((int) (2 * d), 0, (int) (2 * d), 0);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        return btn;
    }

    private View buildExtraKeysBar() {
        float d = getResources().getDisplayMetrics().density;
        extraKeyButtons.clear();
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (4 * d);
        container.setPadding(pad, pad, pad, pad);

        HorizontalScrollView scroll1 = new HorizontalScrollView(this);
        scroll1.setHorizontalScrollBarEnabled(false);
        scroll1.setFillViewport(true);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        scroll1.addView(row1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView scroll2 = new HorizontalScrollView(this);
        scroll2.setHorizontalScrollBarEnabled(false);
        scroll2.setFillViewport(true);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        scroll2.addView(row2, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ctrlBtn = createExtraKey("CTRL", d, v -> {
            ctrlDown = !ctrlDown;
            updateKeyToggleState(ctrlBtn, ctrlDown);
        });
        altBtn = createExtraKey("ALT", d, v -> {
            altDown = !altDown;
            updateKeyToggleState(altBtn, altDown);
        });

        row1.addView(createExtraKey("ESC", d, v -> sendSpecialKey(TerminalKeyMapper.Key.ESC)));
        row1.addView(createExtraKey("TAB", d, v -> sendSpecialKey(TerminalKeyMapper.Key.TAB)));
        row1.addView(ctrlBtn);
        row1.addView(altBtn);
        row1.addView(createExtraKey("\u2191", d, v -> sendSpecialKey(TerminalKeyMapper.Key.UP)));
        row1.addView(createExtraKey("\u2193", d, v -> sendSpecialKey(TerminalKeyMapper.Key.DOWN)));
        row1.addView(createExtraKey("\u2190", d, v -> sendSpecialKey(TerminalKeyMapper.Key.LEFT)));
        row1.addView(createExtraKey("\u2192", d, v -> sendSpecialKey(TerminalKeyMapper.Key.RIGHT)));
        row1.addView(createExtraKey("HOME", d, v -> sendSpecialKey(TerminalKeyMapper.Key.HOME)));
        row1.addView(createExtraKey("END", d, v -> sendSpecialKey(TerminalKeyMapper.Key.END)));
        row1.addView(createExtraKey("PGUP", d, v -> sendSpecialKey(TerminalKeyMapper.Key.PGUP)));
        row1.addView(createExtraKey("PGDN", d, v -> sendSpecialKey(TerminalKeyMapper.Key.PGDN)));

        row2.addView(createExtraKey("Ctrl+C", d, v -> writeControlByte((byte) 3)));
        row2.addView(createExtraKey("Ctrl+D", d, v -> writeControlByte((byte) 4)));
        row2.addView(createExtraKey("Ctrl+Z", d, v -> writeControlByte((byte) 26)));
        row2.addView(createExtraKey("Ctrl+L", d, v -> writeControlByte((byte) 12)));
        String[] syms = new String[]{"/", "-", "|", "~", "$", "\"", "'", "&"};
        for (String s : syms) {
            row2.addView(createExtraKey(s, d, v -> writeToActiveSession(s)));
        }

        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.bottomMargin = (int) (3 * d);
        container.addView(scroll1, r1Lp);
        container.addView(scroll2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private MaterialButton createExtraKey(String text, float d, View.OnClickListener listener) {
        MaterialButton btn = new MaterialButton(this);
        btn.setText(text);
        btn.setTextSize(12f);
        btn.setAllCaps(false);
        btn.setGravity(Gravity.CENTER);
        btn.setIncludeFontPadding(false);
        btn.setTextColor(currentTheme != null ? currentTheme.fg : Color.WHITE);
        btn.setBackgroundTintList(ColorStateList.valueOf(currentTheme != null ? currentTheme.surfaceVariant : 0xFF282A31));
        if (currentTheme != null) {
            btn.setStrokeColor(ColorStateList.valueOf(currentTheme.divider));
            btn.setStrokeWidth(Math.max(1, (int) d));
        }
        btn.setCornerRadius((int) (8 * d));
        btn.setInsetTop(0);
        btn.setInsetBottom(0);
        btn.setPadding((int) (8 * d), (int) (4 * d), (int) (8 * d), (int) (4 * d));
        btn.setMinimumWidth((int) (40 * d));
        btn.setMinWidth((int) (40 * d));
        btn.setMinimumHeight((int) (33 * d));
        btn.setMinHeight((int) (33 * d));
        btn.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins((int) (2 * d), 0, (int) (2 * d), 0);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(listener);
        extraKeyButtons.add(btn);
        return btn;
    }

    private void updateKeyToggleState(MaterialButton btn, boolean active) {
        if (btn == null || currentTheme == null) return;
        styleThemedButton(btn,
                active ? currentTheme.accent : currentTheme.surfaceVariant,
                active ? currentTheme.onAccent : currentTheme.fg,
                active ? currentTheme.accent : currentTheme.divider,
                1);
    }

    private void sendSpecialKey(TerminalKeyMapper.Key key) {
        String seq = TerminalKeyMapper.escapeSequenceFor(key, ctrlDown, altDown);
        if (ctrlDown) {
            ctrlDown = false;
            updateKeyToggleState(ctrlBtn, false);
        }
        if (altDown) {
            altDown = false;
            updateKeyToggleState(altBtn, false);
        }
        writeToActiveSession(seq);
    }

    private void writeControlByte(byte b) {
        SessionTab tab = activeTab();
        if (tab == null) return;
        if (tab.shizukuProcess != null && tab.shizukuStdin != null) {
            if (b == 3) {
                try {
                    tab.shizukuProcess.destroy();
                } catch (Throwable ignored) {}
                appendRawToEmulator(tab, "\r\n\u001B[1;31m^C [Interrupted]\u001B[0m\r\n");
            } else {
                shizukuExecutor.execute(() -> {
                    try {
                        tab.shizukuStdin.write(b);
                        tab.shizukuStdin.flush();
                    } catch (Throwable ignored) {}
                });
            }
            return;
        }
        if (tab.session != null) {
            tab.session.write(new byte[]{b}, 0, 1);
        }
    }

    private void writeToActiveSession(String text) {
        SessionTab tab = activeTab();
        if (tab == null || text == null) return;
        if (tab.shizukuProcess != null && tab.shizukuStdin != null) {
            final String send = text.replace('\r', '\n');
            shizukuExecutor.execute(() -> {
                try {
                    tab.shizukuStdin.write(send.getBytes(StandardCharsets.UTF_8));
                    tab.shizukuStdin.flush();
                } catch (Throwable ignored) {}
            });
            return;
        }
        if (tab.session != null) {
            tab.session.write(text);
        }
    }

    // --- Tab & Session Lifecycle ---

    @Nullable
    private SessionTab activeTab() {
        if (activeTabIndex >= 0 && activeTabIndex < tabs.size()) {
            return tabs.get(activeTabIndex);
        }
        return null;
    }

    private SessionTab createTabFromIntent(@Nullable Intent intent) {
        String initialCmd = intent != null ? intent.getStringExtra(EXTRA_INITIAL_COMMAND) : null;
        String scriptPath = intent != null ? intent.getStringExtra(EXTRA_SCRIPT_PATH) : null;
        String scriptName = intent != null ? intent.getStringExtra(EXTRA_SCRIPT_NAME) : null;
        String workingDir = intent != null ? intent.getStringExtra(EXTRA_WORKING_DIR) : null;
        boolean asRoot = intent != null && intent.getBooleanExtra(EXTRA_RUN_AS_ROOT, false);
        String execMode = intent != null ? intent.getStringExtra(EXTRA_EXEC_MODE) : null;
        String interpreter = intent != null ? intent.getStringExtra(EXTRA_INTERPRETER) : TerminalPrefs.INTERP_AUTO;
        String scriptArgs = intent != null ? intent.getStringExtra(EXTRA_SCRIPT_ARGS) : "";
        String scriptEnv = intent != null ? intent.getStringExtra(EXTRA_SCRIPT_ENV) : "";
        boolean keepShell = intent != null && intent.getBooleanExtra(EXTRA_KEEP_SHELL, false);

        if (TextUtils.isEmpty(execMode)) {
            if (asRoot) {
                execMode = TerminalPrefs.MODE_ROOT;
            } else if (PrivilegeManager.Root.isRootMode(this) && PrivilegeManager.Root.isRootAvailable(this)) {
                execMode = TerminalPrefs.MODE_ROOT;
            } else {
                execMode = TerminalPrefs.MODE_STANDARD;
            }
        }
        if (TextUtils.isEmpty(interpreter)) interpreter = TerminalPrefs.INTERP_AUTO;
        if (scriptArgs == null) scriptArgs = "";
        if (scriptEnv == null) scriptEnv = "";

        boolean isScript = !TextUtils.isEmpty(scriptPath);
        boolean privileged = TerminalPrefs.MODE_ROOT.equals(execMode)
                || TerminalPrefs.MODE_SHIZUKU.equals(execMode);
        workingDir = resolveWorkingDir(workingDir, scriptPath, privileged);
        String title = isScript
                ? (!TextUtils.isEmpty(scriptName) ? scriptName : new File(scriptPath).getName())
                : (TerminalPrefs.MODE_ROOT.equals(execMode) ? "Root #" + nextTabId : "Shell #" + nextTabId);

        SessionTab tab = new SessionTab(
                nextTabId++, title, execMode, isScript, scriptPath, scriptName,
                workingDir, initialCmd, interpreter, scriptArgs, scriptEnv, keepShell
        );
        startSessionForTab(tab);
        return tab;
    }

    static String resolveWorkingDirPath(@Nullable String workingDir,
                                        @Nullable String scriptPath,
                                        boolean privileged,
                                        @NonNull String fallbackDir) {
        String wd = workingDir != null ? workingDir.trim() : null;
        String scriptParent = parentOfPath(scriptPath);
        if (privileged) {
            if (wd != null && wd.startsWith("/")) return wd;
            if (scriptParent != null && scriptParent.startsWith("/")) return scriptParent;
        } else {
            if (wd != null && new File(wd).isDirectory()) return wd;
            if (scriptParent != null && new File(scriptParent).isDirectory()) return scriptParent;
        }
        return fallbackDir;
    }

    @Nullable
    private static String parentOfPath(@Nullable String path) {
        if (path == null) return null;
        String trimmed = path.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("/")) {
            int slash = trimmed.lastIndexOf('/');
            if (slash > 0) return trimmed.substring(0, slash);
            if (slash == 0) return "/";
            return null;
        }
        return new File(trimmed).getParent();
    }

    private String resolveWorkingDir(@Nullable String workingDir, @Nullable String scriptPath, boolean privileged) {
        File ext = Environment.getExternalStorageDirectory();
        String fallback = (ext != null && ext.exists()) ? ext.getAbsolutePath() : getFilesDir().getAbsolutePath();
        return resolveWorkingDirPath(workingDir, scriptPath, privileged, fallback);
    }

    private void startSessionForTab(SessionTab tab) {
        tab.startTimeMs = System.currentTimeMillis();
        tab.endTimeMs = 0L;
        tab.finished = false;
        tab.exitCode = 0;

        String execScriptPath = tab.scriptPath;
        if (tab.isScript && tab.scriptPath != null) {
            execScriptPath = sanitizeScriptIfNeeded(tab.scriptPath);
        }

        if (TerminalPrefs.MODE_SHIZUKU.equals(tab.mode) && PrivilegeManager.Shizuku.ready()) {
            startShizukuTab(tab, execScriptPath);
            return;
        }

        boolean useRoot = TerminalPrefs.MODE_ROOT.equals(tab.mode)
                && RootManager.getInstance(this).isRootAvailable();

        String shellExecutable;
        String[] shellArgs;

        if (tab.isScript && execScriptPath != null) {
            String scriptCmd = buildScriptCommand(execScriptPath, tab);
            if (useRoot) {
                shellExecutable = RootManager.getInstance(this).suBinary();
                String nsWrapped = wrapWithMountNamespace(scriptCmd);
                shellArgs = new String[]{shellExecutable, "-c", nsWrapped};
            } else {
                shellExecutable = "/system/bin/sh";
                shellArgs = new String[]{shellExecutable, "-c", scriptCmd};
            }
        } else {
            if (useRoot) {
                shellExecutable = RootManager.getInstance(this).suBinary();
                if (!TextUtils.isEmpty(tab.initialCommand)) {
                    String cmd = "cd " + ShellQuote.escapeShellArg(tab.workingDir) + " 2>/dev/null; "
                            + tab.initialCommand + "; exec /system/bin/sh -i";
                    shellArgs = new String[]{shellExecutable, "-c", wrapWithMountNamespace(cmd)};
                } else {
                    String cmd = "cd " + ShellQuote.escapeShellArg(tab.workingDir) + " 2>/dev/null; exec /system/bin/sh -i";
                    shellArgs = new String[]{shellExecutable, "-c", wrapWithMountNamespace(cmd)};
                }
            } else {
                shellExecutable = "/system/bin/sh";
                if (!TextUtils.isEmpty(tab.initialCommand)) {
                    shellArgs = new String[]{shellExecutable, "-c",
                            "cd " + ShellQuote.escapeShellArg(tab.workingDir) + " 2>/dev/null; "
                                    + tab.initialCommand + "; exec /system/bin/sh -i"};
                } else {
                    shellArgs = new String[]{shellExecutable, "-i"};
                }
            }
        }

        String[] envArray = buildEnvironment(tab);
        String safeCwd = tab.workingDir;
        try {
            File wd = new File(safeCwd);
            if (!wd.isDirectory() || !wd.canRead()) {
                safeCwd = getFilesDir().getAbsolutePath();
            }
        } catch (Throwable ignored) {
            safeCwd = getFilesDir().getAbsolutePath();
        }

        try {
            tab.session = new TerminalSession(
                    shellExecutable, safeCwd, shellArgs, envArray, null, this);
        } catch (Throwable t) {
            MpFeedback.show(this, "Terminal launch failed: " + t.getMessage(), null);
        }
    }

    private void startShizukuTab(SessionTab tab, @Nullable String execScriptPath) {
        // Host PTY running a quiet holder so TerminalView renders ANSI colors natively.
        String[] envArray = buildEnvironment(tab);
        try {
            tab.session = new TerminalSession(
                    "/system/bin/sh",
                    getFilesDir().getAbsolutePath(),
                    new String[]{"/system/bin/sh", "-c", "stty -echo 2>/dev/null; while true; do sleep 3600; done"},
                    envArray,
                    null,
                    this
            );
        } catch (Throwable t) {
            MpFeedback.show(this, "Shizuku terminal init failed: " + t.getMessage(), null);
            return;
        }

        final String cmdToRun;
        if (tab.isScript && execScriptPath != null) {
            cmdToRun = buildScriptCommand(execScriptPath, tab);
        } else if (!TextUtils.isEmpty(tab.initialCommand)) {
            cmdToRun = "cd " + ShellQuote.escapeShellArg(tab.workingDir) + " 2>/dev/null; " + tab.initialCommand;
        } else {
            cmdToRun = "cd " + ShellQuote.escapeShellArg(tab.workingDir) + " 2>/dev/null; /system/bin/sh";
        }

        shizukuExecutor.execute(() -> {
            int exit = -1;
            try {
                ShellSession shizuku = PrivilegeManager.shizukuExplicit();
                Process proc = shizuku.startProcess(cmdToRun);
                if (proc != null) {
                    tab.shizukuProcess = proc;
                    tab.shizukuStdin = proc.getOutputStream();
                    Thread outPump = pumpStreamToEmulator(tab, proc.getInputStream());
                    Thread errPump = pumpStreamToEmulator(tab, proc.getErrorStream());
                    outPump.start();
                    errPump.start();
                    exit = proc.waitFor();
                    try { outPump.join(1000); } catch (InterruptedException ignored) {}
                    try { errPump.join(1000); } catch (InterruptedException ignored) {}
                } else {
                    ShellSession.Result res = shizuku.exec(cmdToRun, 300);
                    if (res != null) {
                        if (!TextUtils.isEmpty(res.stdout)) appendRawToEmulator(tab, res.stdout.replace("\n", "\r\n"));
                        if (!TextUtils.isEmpty(res.stderr)) appendRawToEmulator(tab, "\u001B[31m" + res.stderr.replace("\n", "\r\n") + "\u001B[0m");
                        exit = res.exitCode;
                    }
                }
            } catch (Throwable e) {
                appendRawToEmulator(tab, "\r\n\u001B[1;31m[Shizuku Error] " + e.getMessage() + "\u001B[0m\r\n");
            } finally {
                tab.shizukuProcess = null;
                tab.shizukuStdin = null;
                tab.finished = true;
                tab.exitCode = exit;
                tab.endTimeMs = System.currentTimeMillis();
                final int finalExit = exit;
                mainHandler.post(() -> {
                    rebuildTabStrip();
                    updateStatusStrip();
                    if (activeTab() == tab && getSupportActionBar() != null) {
                        getSupportActionBar().setSubtitle("Shizuku · " + TerminalKeyMapper.formatExitBadge(finalExit));
                    }
                });
            }
        });
    }

    private Thread pumpStreamToEmulator(SessionTab tab, InputStream is) {
        return new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = is.read(buf)) != -1) {
                    String s = new String(buf, 0, n, StandardCharsets.UTF_8).replace("\r\n", "\n").replace("\n", "\r\n");
                    appendRawToEmulator(tab, s);
                }
            } catch (Throwable ignored) {}
        }, "shizuku-pty-pump");
    }

    private void appendRawToEmulator(SessionTab tab, String text) {
        if (text == null || text.isEmpty()) return;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (tab.session != null && tab.session.getEmulator() != null) {
                tab.session.getEmulator().append(bytes, bytes.length);
                if (activeTab() == tab && terminalView != null) {
                    terminalView.onScreenUpdated();
                }
            }
        });
    }

    private String sanitizeScriptIfNeeded(String scriptPath) {
        try {
            File sf = new File(scriptPath);
            if (!sf.exists() || !sf.canRead()) return scriptPath;
            byte[] head = new byte[(int) Math.min(sf.length(), 65536)];
            try (FileInputStream fis = new FileInputStream(sf)) {
                int read = fis.read(head);
                if (read <= 0) return scriptPath;
                if (read >= 4 && head[0] == 0x7f && head[1] == 'E' && head[2] == 'L' && head[3] == 'F') {
                    return scriptPath;
                }
                boolean hasBom = read >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF;
                boolean hasCr = false;
                for (int i = 0; i < read; i++) {
                    if (head[i] == 0) return scriptPath; // binary
                    if (head[i] == '\r') hasCr = true;
                }
                if (hasCr || hasBom) {
                    File sanitizedDir = new File(getCacheDir(), "sanitized_scripts");
                    sanitizedDir.mkdirs();
                    File sanitizedFile = new File(sanitizedDir, sf.getName());
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(sf), StandardCharsets.UTF_8));
                         BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(sanitizedFile), StandardCharsets.UTF_8))) {
                        String line;
                        boolean first = true;
                        while ((line = reader.readLine()) != null) {
                            if (first && line.startsWith("\uFEFF")) {
                                line = line.substring(1);
                            }
                            first = false;
                            writer.write(line);
                            writer.write('\n');
                        }
                    }
                    sanitizedFile.setReadable(true, false);
                    sanitizedFile.setExecutable(true, false);
                    return sanitizedFile.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {}
        return scriptPath;
    }

    private String buildScriptCommand(String execScriptPath, SessionTab tab) {
        StringBuilder sb = new StringBuilder();
        sb.append("if cd ").append(ShellQuote.escapeShellArg(tab.workingDir))
                .append(" 2>/dev/null; then :; ");
        String scriptParent = parentOfPath(tab.scriptPath);
        if (scriptParent != null && scriptParent.startsWith("/") && !scriptParent.equals(tab.workingDir)) {
            sb.append("elif cd ").append(ShellQuote.escapeShellArg(scriptParent))
                    .append(" 2>/dev/null; then :; ");
        }
        sb.append("else cd /sdcard 2>/dev/null || cd /; fi; ");

        // Inject custom env vars if provided
        if (!TextUtils.isEmpty(tab.scriptEnv)) {
            for (String rawLine : tab.scriptEnv.split("\\r?\\n")) {
                String line = rawLine.trim();
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1);
                    if (k.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        sb.append("export ").append(k).append('=').append(ShellQuote.quoteForSh(v)).append("; ");
                    }
                }
            }
        }

        String quotedScript = ShellQuote.escapeShellArg(execScriptPath);
        String argsPart = TextUtils.isEmpty(tab.scriptArgs) ? "" : (" " + tab.scriptArgs);
        sb.append("_s=").append(quotedScript).append("; ");
        sb.append("printf '\\033[1;36m>>> %s%s\\033[0m\\n' ")
                .append(ShellQuote.quoteForSh(tab.title))
                .append(' ')
                .append(ShellQuote.quoteForSh(argsPart))
                .append("; ");

        sb.append("if [ \"$(dd if=\"$_s\" bs=4 count=1 2>/dev/null)\" = \"$(printf '\\177ELF')\" ] || [ ")
                .append(ShellQuote.quoteForSh(tab.interpreter)).append(" = \"direct\" ]; then ")
                .append("chmod +x \"$_s\" 2>/dev/null; ")
                .append("if [ -x \"$_s\" ]; then ( \"$_s\"").append(argsPart).append(" ); _ret=$?; else _ret=126; fi; ")
                .append("if [ $_ret -eq 126 ]; then ")
                .append("_tmp=\"/data/local/tmp/.mp_exec_$$\"; ")
                .append("if cp \"$_s\" \"$_tmp\" 2>/dev/null && chmod 755 \"$_tmp\" 2>/dev/null; then ( \"$_tmp\"").append(argsPart).append(" ); _ret=$?; rm -f \"$_tmp\" 2>/dev/null; fi; ")
                .append("fi; ")
                .append("else ");

        if (TerminalPrefs.INTERP_AUTO.equals(tab.interpreter)) {
            sb.append("_sh=/system/bin/sh; ")
                    .append("_sb=$(head -n 1 \"$_s\" 2>/dev/null); ")
                    .append("case \"$_sb\" in ")
                    .append("\\#*bash*) command -v bash >/dev/null 2>&1 && _sh=bash;; ")
                    .append("\\#*zsh*) command -v zsh >/dev/null 2>&1 && _sh=zsh;; ")
                    .append("\\#*ash*) command -v ash >/dev/null 2>&1 && _sh=ash;; ")
                    .append("\\#*mksh*) command -v mksh >/dev/null 2>&1 && _sh=mksh;; ")
                    .append("\\#*python3*) command -v python3 >/dev/null 2>&1 && _sh=python3;; ")
                    .append("esac; ");
        } else {
            sb.append("_sh=").append(ShellQuote.quoteForSh(tab.interpreter)).append("; ")
                    .append("if ! command -v \"$_sh\" >/dev/null 2>&1 && [ ! -x \"$_sh\" ]; then ")
                    .append("printf '\\033[1;33m[Fallback] %s not found, using /system/bin/sh\\033[0m\\n' \"$_sh\"; _sh=/system/bin/sh; fi; ");
        }

        sb.append("( \"$_sh\" \"$_s\"").append(argsPart).append(" ); _ret=$?; ")
                .append("fi; ");

        sb.append("if [ $_ret -eq 0 ]; then ")
                .append("printf '\\n\\033[1;32m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\\033[0m\\n\\033[1;32m[✓ 进程已结束 · EXIT 0]\\033[0m\\n'; ")
                .append("else ")
                .append("printf '\\n\\033[1;31m━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\\033[0m\\n\\033[1;31m[✗ 进程异常退出 · EXIT %s]\\033[0m\\n' \"$_ret\"; ")
                .append("fi; ");

        if (tab.keepShell) {
            sb.append("printf '\\033[0;36m[已保持交互 Shell · 输入 exit 退出]\\033[0m\\n'; exec /system/bin/sh -i");
        } else {
            sb.append("exit $_ret");
        }
        return sb.toString();
    }

    private static String wrapWithMountNamespace(String payload) {
        String quoted = ShellQuote.quoteForSh(payload);
        return "if command -v nsenter >/dev/null 2>&1 && nsenter --mount=/proc/1/ns/mnt -- /system/bin/true 2>/dev/null; then "
                + "exec nsenter --mount=/proc/1/ns/mnt -- /system/bin/sh -c " + quoted + "; "
                + "elif command -v nsenter >/dev/null 2>&1 && nsenter -t 1 -m -- /system/bin/true 2>/dev/null; then "
                + "exec nsenter -t 1 -m -- /system/bin/sh -c " + quoted + "; "
                + "else exec /system/bin/sh -c " + quoted + "; fi";
    }

    private String[] buildEnvironment(SessionTab tab) {
        Map<String, String> env = new HashMap<>(System.getenv());
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("HOME", getFilesDir().getAbsolutePath());
        env.put("TMPDIR", getCacheDir().getAbsolutePath());
        if (!env.containsKey("LANG")) env.put("LANG", "C.UTF-8");
        String basePath = System.getenv("PATH");
        String extraPath = "/data/adb/magisk:/data/adb/ksu/bin:/data/adb/ap/bin:/system/bin:/system/xbin:/vendor/bin:/data/local/tmp";
        env.put("PATH", !TextUtils.isEmpty(basePath) ? (basePath + ":" + extraPath) : extraPath);
        if (tab.scriptPath != null) {
            env.put("MP_SCRIPT", tab.scriptPath);
        }
        if (tab.workingDir != null) {
            env.put("MP_ORIG_DIR", tab.workingDir);
        }
        if (!TextUtils.isEmpty(tab.scriptEnv)) {
            for (String rawLine : tab.scriptEnv.split("\\r?\\n")) {
                String line = rawLine.trim();
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1);
                    if (k.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        env.put(k, v);
                    }
                }
            }
        }
        String[] arr = new String[env.size()];
        int i = 0;
        for (Map.Entry<String, String> e : env.entrySet()) {
            arr[i++] = e.getKey() + "=" + e.getValue();
        }
        return arr;
    }

    private void selectTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        activeTabIndex = index;
        SessionTab tab = tabs.get(index);
        if (terminalView != null && tab.session != null) {
            terminalView.attachSession(tab.session);
            if (tab.session.getEmulator() != null) {
                tab.session.getEmulator().mColors.reset();
            }
            terminalView.onScreenUpdated();
        }
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(tab.title);
            getSupportActionBar().setSubtitle(tab.workingDir);
        }
        rebuildTabStrip();
        updateStatusStrip();
        invalidateOptionsMenu();
    }

    private void rebuildTabStrip() {
        if (tabStripContainer == null || currentTheme == null) return;
        tabStripContainer.removeAllViews();
        float d = getResources().getDisplayMetrics().density;

        for (int i = 0; i < tabs.size(); i++) {
            final int idx = i;
            SessionTab tab = tabs.get(i);
            boolean selected = (i == activeTabIndex);

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(16 * d);
            bg.setColor(selected ? currentTheme.accentContainer : currentTheme.surfaceVariant);
            bg.setStroke(Math.max(1, (int) d), selected ? currentTheme.accent : currentTheme.divider);
            chip.setBackground(bg);
            chip.setPadding((int) (10 * d), (int) (4 * d), (int) (6 * d), (int) (4 * d));

            // Status dot
            View dot = new View(this);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            int dotColor = !tab.finished ? currentTheme.successFg
                    : (tab.exitCode == 0 ? currentTheme.infoFg : currentTheme.errorFg);
            dotBg.setColor(dotColor);
            dot.setBackground(dotBg);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams((int) (7 * d), (int) (7 * d));
            dotLp.setMarginEnd((int) (6 * d));
            chip.addView(dot, dotLp);

            TextView tv = new TextView(this);
            tv.setText(tab.title);
            tv.setTextSize(12f);
            tv.setSingleLine(true);
            tv.setMaxWidth((int) (140 * d));
            tv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tv.setTextColor(selected ? currentTheme.onAccentContainer : currentTheme.fg);
            tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            chip.addView(tv);

            if (tabs.size() > 1) {
                TextView closeBtn = new TextView(this);
                closeBtn.setText(" \u00D7");
                closeBtn.setTextSize(13f);
                closeBtn.setTextColor(selected
                        ? ColorUtils.setAlphaComponent(currentTheme.onAccentContainer, 0xCC)
                        : currentTheme.fgMuted);
                closeBtn.setPadding((int) (4 * d), 0, (int) (4 * d), 0);
                closeBtn.setOnClickListener(v -> closeTab(idx));
                chip.addView(closeBtn);
            }

            chip.setOnClickListener(v -> selectTab(idx));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.setMarginEnd((int) (6 * d));
            tabStripContainer.addView(chip, chipLp);
        }

        // Add new session '+' chip
        TextView addBtn = new TextView(this);
        addBtn.setText("+");
        addBtn.setTextSize(15f);
        addBtn.setTypeface(null, Typeface.BOLD);
        addBtn.setTextColor(currentTheme.fg);
        addBtn.setGravity(Gravity.CENTER);
        GradientDrawable addBg = new GradientDrawable();
        addBg.setCornerRadius(16 * d);
        addBg.setColor(currentTheme.surfaceVariant);
        addBg.setStroke(Math.max(1, (int) d), currentTheme.divider);
        addBtn.setBackground(addBg);
        addBtn.setPadding((int) (12 * d), (int) (3 * d), (int) (12 * d), (int) (3 * d));
        addBtn.setOnClickListener(v -> showNewTabDialog());
        tabStripContainer.addView(addBtn);
    }

    private void showNewTabDialog() {
        boolean rootAvail = RootManager.getInstance(this).isRootAvailable();
        List<String> items = new ArrayList<>();
        items.add(getString(R.string.terminal_new_standard));
        if (rootAvail) items.add(getString(R.string.terminal_new_root));
        if (PrivilegeManager.Shizuku.ready()) items.add(getString(R.string.terminal_new_shizuku));

        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.terminal_new_session)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    String picked = items.get(which);
                    String mode = TerminalPrefs.MODE_STANDARD;
                    if (picked.equals(getString(R.string.terminal_new_root))) mode = TerminalPrefs.MODE_ROOT;
                    else if (picked.equals(getString(R.string.terminal_new_shizuku))) mode = TerminalPrefs.MODE_SHIZUKU;

                    SessionTab cur = activeTab();
                    boolean privileged = TerminalPrefs.MODE_ROOT.equals(mode)
                            || TerminalPrefs.MODE_SHIZUKU.equals(mode);
                    String cwd = cur != null ? cur.workingDir : resolveWorkingDir(null, null, privileged);
                    String title = (TerminalPrefs.MODE_ROOT.equals(mode) ? "Root" :
                            TerminalPrefs.MODE_SHIZUKU.equals(mode) ? "Shizuku" : "Shell") + " #" + nextTabId;
                    SessionTab tab = new SessionTab(
                            nextTabId++, title, mode, false, null, null,
                            cwd, null, TerminalPrefs.INTERP_AUTO, "", "", false
                    );
                    startSessionForTab(tab);
                    tabs.add(tab);
                    selectTab(tabs.size() - 1);
                }));
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        SessionTab tab = tabs.remove(index);
        destroyTabSession(tab);
        if (tabs.isEmpty()) {
            finish();
            return;
        }
        int nextIdx = Math.min(index, tabs.size() - 1);
        selectTab(nextIdx);
    }

    private void destroyTabSession(SessionTab tab) {
        if (tab.shizukuProcess != null) {
            try { tab.shizukuProcess.destroy(); } catch (Throwable ignored) {}
            tab.shizukuProcess = null;
        }
        if (tab.session != null) {
            try { tab.session.finishIfRunning(); } catch (Throwable ignored) {}
        }
    }

    private void rerunActiveTab() {
        SessionTab tab = activeTab();
        if (tab == null) return;
        destroyTabSession(tab);
        startSessionForTab(tab);
        selectTab(activeTabIndex);
        MpFeedback.show(this, getString(R.string.terminal_restarted), null);
    }

    private void updateStatusStrip() {
        SessionTab tab = activeTab();
        if (tab == null || currentTheme == null) return;
        float d = getResources().getDisplayMetrics().density;

        // Mode badge
        String modeLabel;
        int modeBg;
        int modeFg;
        if (TerminalPrefs.MODE_ROOT.equals(tab.mode)) {
            modeLabel = "ROOT";
            modeBg = currentTheme.errorBg;
            modeFg = currentTheme.errorFg;
        } else if (TerminalPrefs.MODE_SHIZUKU.equals(tab.mode)) {
            modeLabel = "SHIZUKU";
            modeBg = currentTheme.infoBg;
            modeFg = currentTheme.infoFg;
        } else {
            modeLabel = "SH";
            modeBg = currentTheme.surfaceVariant;
            modeFg = currentTheme.fgMuted;
        }
        modeBadgeTv.setText(modeLabel);
        modeBadgeTv.setTextColor(modeFg);
        GradientDrawable mb = new GradientDrawable();
        mb.setCornerRadius(6 * d);
        mb.setColor(modeBg);
        mb.setStroke(Math.max(1, (int) d), ColorUtils.setAlphaComponent(modeFg, 0x44));
        modeBadgeTv.setBackground(mb);

        // Exit / Running badge
        GradientDrawable eb = new GradientDrawable();
        eb.setCornerRadius(6 * d);
        int exitFg;
        if (!tab.finished) {
            exitBadgeTv.setText(R.string.shell_exit_running);
            exitFg = currentTheme.successFg;
            eb.setColor(currentTheme.successBg);
        } else if (tab.exitCode == 0) {
            exitBadgeTv.setText("EXIT 0");
            exitFg = currentTheme.infoFg;
            eb.setColor(currentTheme.infoBg);
        } else {
            exitBadgeTv.setText(TerminalKeyMapper.formatExitBadge(tab.exitCode));
            exitFg = currentTheme.errorFg;
            eb.setColor(currentTheme.errorBg);
        }
        exitBadgeTv.setTextColor(exitFg);
        eb.setStroke(Math.max(1, (int) d), ColorUtils.setAlphaComponent(exitFg, 0x44));
        exitBadgeTv.setBackground(eb);

        // Elapsed timer
        long end = tab.finished && tab.endTimeMs > 0 ? tab.endTimeMs : System.currentTimeMillis();
        long elapsedSec = Math.max(0L, (end - tab.startTimeMs) / 1000L);
        timerTv.setText(String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L));

        // Smart primary action button: Interrupt while running, Re-run once finished
        if (!tab.finished) {
            sessionActionBtn.setText(R.string.terminal_interrupt);
            styleThemedButton(sessionActionBtn, currentTheme.errorBg, currentTheme.errorFg,
                    ColorUtils.setAlphaComponent(currentTheme.errorFg, 0x55), 1);
        } else {
            sessionActionBtn.setText(R.string.terminal_rerun);
            styleThemedButton(sessionActionBtn, currentTheme.accent, currentTheme.onAccent, currentTheme.accent, 0);
        }
        sessionActionBtn.setVisibility(View.VISIBLE);
    }

    // --- Menus & Settings ---

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuItem settings = menu.add(0, MENU_SETTINGS, 0, tintedActionTitle(R.string.terminal_settings));
        settings.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);

        menu.add(0, MENU_NEW_TAB, 1, R.string.terminal_new_session);
        SessionTab tab = activeTab();
        if (tab != null && (tab.isScript || tab.finished)) {
            menu.add(0, MENU_RERUN, 2, R.string.terminal_rerun);
        }
        menu.add(0, MENU_SAVE_LOG, 3, R.string.terminal_save_log);
        menu.add(0, MENU_COPY_ALL, 4, R.string.terminal_copy_all);
        menu.add(0, MENU_PASTE, 5, R.string.terminal_paste);
        menu.add(0, MENU_CLEAR, 6, R.string.terminal_clear);
        menu.add(0, MENU_TOGGLE_IME, 7, R.string.terminal_toggle_ime);
        menu.add(0, MENU_EXIT, 8, R.string.exit);
        if (toolbar != null) {
            toolbar.post(this::applyToolbarChrome);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem settings = menu.findItem(MENU_SETTINGS);
        if (settings != null) {
            settings.setTitle(tintedActionTitle(R.string.terminal_settings));
        }
        if (toolbar != null) {
            toolbar.post(this::applyToolbarChrome);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        } else if (id == MENU_EXIT) {
            finish();
            return true;
        } else if (id == MENU_RERUN) {
            rerunActiveTab();
            return true;
        } else if (id == MENU_NEW_TAB) {
            showNewTabDialog();
            return true;
        } else if (id == MENU_SETTINGS) {
            showTerminalSettingsDialog();
            return true;
        } else if (id == MENU_SAVE_LOG) {
            saveTranscriptLog();
            return true;
        } else if (id == MENU_CLEAR) {
            SessionTab tab = activeTab();
            if (tab != null && tab.session != null) {
                tab.session.reset();
                if (terminalView != null) terminalView.onScreenUpdated();
            }
            return true;
        } else if (id == MENU_COPY_ALL) {
            copyAllOutput();
            return true;
        } else if (id == MENU_PASTE) {
            SessionTab tab = activeTab();
            if (tab != null) onPasteTextFromClipboard(tab.session);
            return true;
        } else if (id == MENU_TOGGLE_IME) {
            toggleKeyboard();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void showTerminalSettingsDialog() {
        MaterialAlertDialogBuilder builder = BaseDialog.builder(this);
        Context dc = builder.getContext();
        float d = dc.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * d);

        LinearLayout box = new LinearLayout(dc);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, (int) (10 * d), pad, (int) (6 * d));

        // 1. Font size slider
        TextView fontLabel = new TextView(dc);
        fontLabel.setText(getString(R.string.terminal_font_size, currentTextSizeSp));
        fontLabel.setTextSize(13f);
        box.addView(fontLabel);

        SeekBar fontSeek = new SeekBar(dc);
        fontSeek.setMax(32); // 8.0 to 24.0 in 0.5sp steps
        fontSeek.setProgress(Math.round((currentTextSizeSp - 8f) * 2f));
        fontSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentTextSizeSp = 8f + (progress * 0.5f);
                fontLabel.setText(getString(R.string.terminal_font_size, currentTextSizeSp));
                TerminalPrefs.setFontSizeSp(TerminalActivity.this, currentTextSizeSp);
                applyFontSize();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(fontSeek);

        // 2. Color Theme Selector Button
        MaterialButton themeBtn = new MaterialButton(dc);
        themeBtn.setText(getString(R.string.terminal_color_scheme, currentTheme.name));
        themeBtn.setAllCaps(false);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = (int) (10 * d);
        themeBtn.setLayoutParams(btnLp);
        themeBtn.setOnClickListener(v -> showThemePickerDialog(themeBtn));
        box.addView(themeBtn);

        // 3. Cursor style button
        String[] cursorNames = new String[]{
                getString(R.string.terminal_cursor_block),
                getString(R.string.terminal_cursor_underline),
                getString(R.string.terminal_cursor_bar)
        };
        MaterialButton cursorBtn = new MaterialButton(dc);
        cursorBtn.setText(getString(R.string.terminal_cursor_style, cursorNames[currentCursorStyle]));
        cursorBtn.setAllCaps(false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = (int) (6 * d);
        cursorBtn.setLayoutParams(cLp);
        cursorBtn.setOnClickListener(v -> {
            currentCursorStyle = (currentCursorStyle + 1) % 3;
            TerminalPrefs.setCursorStyle(this, currentCursorStyle);
            cursorBtn.setText(getString(R.string.terminal_cursor_style, cursorNames[currentCursorStyle]));
            if (terminalView != null) terminalView.invalidate();
        });
        box.addView(cursorBtn);

        // 4. Keep screen on
        MaterialSwitch keepOnSwitch = new MaterialSwitch(dc);
        keepOnSwitch.setText(R.string.reader_keep_screen_on);
        keepOnSwitch.setChecked(keepScreenOn);
        keepOnSwitch.setOnCheckedChangeListener((b, checked) -> {
            keepScreenOn = checked;
            TerminalPrefs.setKeepScreenOn(this, checked);
            applyKeepScreenOn();
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.topMargin = (int) (8 * d);
        keepOnSwitch.setLayoutParams(swLp);
        box.addView(keepOnSwitch);

        // 5. Show Extra Keys
        MaterialSwitch extraKeysSwitch = new MaterialSwitch(dc);
        extraKeysSwitch.setText(R.string.terminal_show_extra_keys);
        extraKeysSwitch.setChecked(showExtraKeys);
        extraKeysSwitch.setOnCheckedChangeListener((b, checked) -> {
            showExtraKeys = checked;
            TerminalPrefs.setShowExtraKeys(this, checked);
            applyBarVisibility();
        });
        box.addView(extraKeysSwitch);

        // 6. Show Command Input Bar
        MaterialSwitch inputBarSwitch = new MaterialSwitch(dc);
        inputBarSwitch.setText(R.string.terminal_show_input_bar);
        inputBarSwitch.setChecked(showInputBar);
        inputBarSwitch.setOnCheckedChangeListener((b, checked) -> {
            showInputBar = checked;
            TerminalPrefs.setShowInputBarInTerminal(this, checked);
            applyBarVisibility();
        });
        box.addView(inputBarSwitch);

        DialogUtil.showHorizontal(builder
                .setTitle(R.string.terminal_settings)
                .setView(box)
                .setPositiveButton(android.R.string.ok, null));
    }

    private void showThemePickerDialog(@Nullable MaterialButton labelBtn) {
        TerminalPrefs.ThemeSpec[] available = TerminalPrefs.getAvailableThemes(this);
        String[] names = new String[available.length];
        int checked = 0;
        for (int i = 0; i < available.length; i++) {
            names[i] = available[i].name;
            if (available[i].id.equals(currentTheme.id)) checked = i;
        }
        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.terminal_choose_theme)
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    currentTheme = available[which];
                    TerminalPrefs.setThemeId(this, currentTheme.id);
                    applyThemeChrome();
                    if (labelBtn != null) {
                        labelBtn.setText(getString(R.string.terminal_color_scheme, currentTheme.name));
                    }
                    dialog.dismiss();
                }));
    }

    private void showContextQuickMenu() {
        String[] actions = new String[]{
                getString(R.string.terminal_copy_all),
                getString(R.string.terminal_paste),
                getString(R.string.terminal_clear),
                getString(R.string.terminal_save_log),
                getString(R.string.terminal_choose_theme),
                getString(R.string.terminal_settings)
        };
        DialogUtil.showHorizontal(BaseDialog.builder(this)
                .setTitle(R.string.terminal_title)
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0 -> copyAllOutput();
                        case 1 -> {
                            SessionTab tab = activeTab();
                            if (tab != null) onPasteTextFromClipboard(tab.session);
                        }
                        case 2 -> {
                            SessionTab tab = activeTab();
                            if (tab != null && tab.session != null) {
                                tab.session.reset();
                                if (terminalView != null) terminalView.onScreenUpdated();
                            }
                        }
                        case 3 -> saveTranscriptLog();
                        case 4 -> showThemePickerDialog(null);
                        case 5 -> showTerminalSettingsDialog();
                    }
                }));
    }

    private void toggleKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        View target = (showInputBar && cmdInput != null && cmdInput.hasFocus()) ? cmdInput : terminalView;
        if (imm != null && target != null) {
            target.requestFocus();
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, InputMethodManager.HIDE_IMPLICIT_ONLY);
        }
    }

    @Nullable
    private String getActiveTranscriptText() {
        SessionTab tab = activeTab();
        if (tab != null && tab.session != null && tab.session.getEmulator() != null) {
            return tab.session.getEmulator().getScreen().getTranscriptTextWithFullLinesJoined();
        }
        return null;
    }

    private void copyAllOutput() {
        String fullText = getActiveTranscriptText();
        if (fullText != null && !fullText.isEmpty()) {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("terminal", fullText));
                MpFeedback.show(this, getString(android.R.string.copy), null);
            }
        }
    }

    private void saveTranscriptLog() {
        String text = getActiveTranscriptText();
        if (text == null || text.trim().isEmpty()) {
            MpFeedback.show(this, getString(R.string.sh_no_output), null);
            return;
        }
        try {
            File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (dl == null || (!dl.exists() && !dl.mkdirs())) {
                dl = getExternalFilesDir(null);
            }
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            SessionTab tab = activeTab();
            String safePrefix = tab != null ? tab.title.replaceAll("[^A-Za-z0-9._-]", "_") : "terminal";
            File out = new File(dl, "MPlite_" + safePrefix + "_" + ts + ".log");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            }
            MpFeedback.show(this, getString(R.string.terminal_log_saved, out.getAbsolutePath()), null);
        } catch (Throwable e) {
            MpFeedback.show(this, getString(R.string.shell_log_save_failed, e.getMessage()), null);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(timerTickRunnable);
        for (SessionTab tab : tabs) {
            destroyTabSession(tab);
        }
        tabs.clear();
        shizukuExecutor.shutdownNow();
    }

    // --- TerminalSessionClient ---

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        SessionTab cur = activeTab();
        if (cur != null && cur.session == changedSession && terminalView != null) {
            terminalView.onScreenUpdated();
        }
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
        if (changedSession == null || TextUtils.isEmpty(changedSession.getTitle())) return;
        for (SessionTab tab : tabs) {
            if (tab.session == changedSession && !tab.isScript) {
                tab.title = changedSession.getTitle();
                mainHandler.post(() -> {
                    rebuildTabStrip();
                    if (activeTab() == tab && getSupportActionBar() != null) {
                        getSupportActionBar().setTitle(tab.title);
                    }
                });
                break;
            }
        }
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        SessionTab matchedTab = null;
        for (SessionTab tab : tabs) {
            if (tab.session == finishedSession) {
                matchedTab = tab;
                break;
            }
        }
        if (matchedTab != null && matchedTab.shizukuProcess == null) {
            stripTermuxCompletionBanner(finishedSession, matchedTab);
        }
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            for (SessionTab tab : tabs) {
                if (tab.session == finishedSession) {
                    tab.finished = true;
                    tab.exitCode = finishedSession.getExitStatus();
                    tab.endTimeMs = System.currentTimeMillis();
                    rebuildTabStrip();
                    if (activeTab() == tab) {
                        updateStatusStrip();
                        invalidateOptionsMenu();
                        if (getSupportActionBar() != null) {
                            getSupportActionBar().setSubtitle(
                                    tab.workingDir + " · " + TerminalKeyMapper.formatExitBadge(tab.exitCode));
                        }
                    }
                    break;
                }
            }
            MpFeedback.show(this, getString(R.string.terminal_session_finished), null);
        });
    }

    private void stripTermuxCompletionBanner(TerminalSession session, @Nullable SessionTab tab) {
        if (session == null) return;
        TerminalEmulator emulator = session.getEmulator();
        if (emulator == null) return;
        int exit = session.getExitStatus();
        String termuxMsg = "[Process completed";
        if (exit > 0) {
            termuxMsg += " (code " + exit + ")";
        } else if (exit < 0) {
            termuxMsg += " (signal " + (-exit) + ")";
        }
        termuxMsg += " - press Enter]";

        int cols = Math.max(1, emulator.mColumns);
        int wrappedLines = Math.max(1, (termuxMsg.length() + cols - 1) / cols);
        StringBuilder seq = new StringBuilder();
        seq.append("\r\033[2K");
        for (int i = 1; i < wrappedLines; i++) {
            seq.append("\033[1A\r\033[2K");
        }
        if (tab != null && tab.isScript) {
            // buildScriptCommand already printed the colored Chinese exit banner ending with \n;
            // move back over the extra blank line from Termux's leading \r\n without erasing script output.
            seq.append("\033[1A\r");
        } else {
            // Interactive shell exited: show unified Chinese banner in place of Termux's English line.
            if (exit == 0) {
                seq.append("\033[1;32m[✓ 会话已结束 · EXIT 0]\033[0m\r\n");
            } else {
                seq.append("\033[1;31m[✗ 会话已结束 · EXIT ").append(exit).append("]\033[0m\r\n");
            }
        }
        byte[] bytes = seq.toString().getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        if (terminalView != null && activeTab() == tab) {
            terminalView.onScreenUpdated();
        }
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null && text != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text));
            MpFeedback.show(this, getString(android.R.string.copy), null);
        }
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null && clipboard.hasPrimaryClip() && clipboard.getPrimaryClip() != null) {
            CharSequence text = clipboard.getPrimaryClip().getItemAt(0).getText();
            if (text != null) {
                writeToActiveSession(text.toString());
            }
        }
    }

    @Override public void onBell(TerminalSession session) {}
    @Override public void onColorsChanged(TerminalSession session) {}
    @Override public void onTerminalCursorStateChange(boolean state) {}

    @Override
    public Integer getTerminalCursorStyle() {
        return currentCursorStyle;
    }

    @Override public void logError(String tag, String message) {}
    @Override public void logWarn(String tag, String message) {}
    @Override public void logInfo(String tag, String message) {}
    @Override public void logDebug(String tag, String message) {}
    @Override public void logVerbose(String tag, String message) {}
    @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {}
    @Override public void logStackTrace(String tag, Exception e) {}

    // --- TerminalViewClient ---

    @Override
    public float onScale(float scale) {
        if (terminalView == null) return 1.0f;
        if (scale < 0.9f || scale > 1.1f) {
            boolean increase = scale > 1.0f;
            currentTextSizeSp = TerminalKeyMapper.clampFontSizeSp(currentTextSizeSp + (increase ? 0.5f : -0.5f));
            TerminalPrefs.setFontSizeSp(this, currentTextSizeSp);
            applyFontSize();
            return 1.0f;
        }
        return scale;
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        if (terminalView != null) {
            terminalView.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    @Override public boolean shouldBackButtonBeMappedToEscape() { return false; }
    @Override public boolean shouldEnforceCharBasedInput() { return false; }
    @Override public boolean shouldUseCtrlSpaceWorkaround() { return false; }
    @Override public boolean isTerminalViewSelected() { return true; }
    @Override public void copyModeChanged(boolean copyMode) {}

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
        if (keyCode == KeyEvent.KEYCODE_ENTER && session != null && !session.isRunning()) {
            rerunActiveTab();
            return true;
        }
        return false;
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent e) { return false; }

    @Override
    public boolean onLongPress(MotionEvent event) {
        showContextQuickMenu();
        return true;
    }

    @Override
    public boolean readControlKey() {
        boolean val = ctrlDown;
        if (ctrlDown) {
            ctrlDown = false;
            updateKeyToggleState(ctrlBtn, false);
        }
        return val;
    }

    @Override
    public boolean readAltKey() {
        boolean val = altDown;
        if (altDown) {
            altDown = false;
            updateKeyToggleState(altBtn, false);
        }
        return val;
    }

    @Override public boolean readShiftKey() { return false; }
    @Override public boolean readFnKey() { return false; }

    @Override
    public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
        SessionTab tab = activeTab();
        if (tab != null && tab.shizukuProcess != null && tab.shizukuStdin != null) {
            if (ctrlDown && codePoint >= 'a' && codePoint <= 'z') {
                writeControlByte((byte) (codePoint - 'a' + 1));
            } else {
                writeToActiveSession(new String(Character.toChars(codePoint)));
            }
            return true;
        }
        return false;
    }

    @Override
    public void onEmulatorSet() {
        SessionTab tab = activeTab();
        if (tab != null && tab.session != null && tab.session.getEmulator() != null) {
            tab.session.getEmulator().mColors.reset();
        }
        if (terminalView != null) {
            terminalView.invalidate();
        }
    }
}
