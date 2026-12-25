package io.github.abdurazaaqmohammed.ui.common.util;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.view.ViewGroup;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.ButtonBarLayout;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

public class DialogUtil {
    private static final WeakHashMap<View, int[]> INITIAL_PADDING = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> FULLSCREEN_ROOTS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> OPT_OUT_FULLSCREEN = new WeakHashMap<>();
    private static final WeakHashMap<View, View.OnLayoutChangeListener> BUTTON_BAR_LISTENERS = new WeakHashMap<>();
    private final Activity context;

    public DialogUtil(Activity c) {
        this.context = c;
    }

    public MaterialAlertDialogBuilder getDialogBuilder() {
        return new MaterialAlertDialogBuilder(context) {
            @NonNull
            @Override
            public AlertDialog show() {
                AlertDialog dialog = super.show();
                keepButtonsHorizontal(dialog);
                return dialog;
            }
        };
    }

    public static AlertDialog showHorizontal(MaterialAlertDialogBuilder builder) {
        AlertDialog dialog = builder.show();
        keepButtonsHorizontal(dialog);
        return dialog;
    }

    /**
     * Applies the app font to a shown dialog's title, message, and buttons.
     * Inflated dialog chrome bypasses the activity inflater's font factory.
     * Do nothing for a null dialog.
     */
    public static void applyAppFont(AlertDialog dialog) {
        if (dialog == null) return;
        AppFont.applyTo(dialog.findViewById(androidx.appcompat.R.id.alertTitle));
        AppFont.applyTo(dialog.findViewById(android.R.id.message));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_NEGATIVE));
        AppFont.applyTo(dialog.getButton(AlertDialog.BUTTON_NEUTRAL));
    }

    /**
     * Keeps a dialog's action buttons readable without ever eclipsing siblings:
     * fits them onto one compact horizontal row whenever possible, and locks
     * AppCompat {@link ButtonBarLayout} auto-stacking off so fallback vertical
     * stacking never reverts to horizontal with full-width children.
     */
    public static void markNonFullscreen(Dialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        View decor = dialog.getWindow().getDecorView();
        if (decor != null) OPT_OUT_FULLSCREEN.put(decor, Boolean.TRUE);
    }

    public static boolean isFullscreenRoot(View view) {
        if (view == null) return false;
        View root = view.getRootView();
        return root != null && Boolean.TRUE.equals(FULLSCREEN_ROOTS.get(root));
    }

    public static void makeFullscreen(Dialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        Window w = dialog.getWindow();
        View decor = w.getDecorView();
        if (decor == null || Boolean.TRUE.equals(OPT_OUT_FULLSCREEN.get(decor))) return;
        Context ctx = dialog.getContext();
        int surfaceColor = resolveSurfaceColor(ctx);
        w.setBackgroundDrawable(new ColorDrawable(surfaceColor));
        decor.setPadding(0, 0, 0, 0);
        w.setGravity(Gravity.FILL);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int mode = w.getAttributes().softInputMode;
        int state = mode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE;
        w.setSoftInputMode(state | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        WindowCompat.setDecorFitsSystemWindows(w, false);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            w.setStatusBarColor(surfaceColor);
            w.setNavigationBarColor(surfaceColor);
        }
        boolean isLight = ColorUtils.calculateLuminance(surfaceColor) > 0.5;
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(w, decor);
        if (controller != null) {
            controller.setAppearanceLightStatusBars(isLight);
            controller.setAppearanceLightNavigationBars(isLight);
        }
        if (dialog instanceof AlertDialog ad) {
            View parentPanel = ad.findViewById(androidx.appcompat.R.id.parentPanel);
            View customPanel = ad.findViewById(androidx.appcompat.R.id.customPanel);
            View custom = ad.findViewById(android.R.id.custom);
            View contentPanel = ad.findViewById(androidx.appcompat.R.id.contentPanel);
            if (parentPanel != null) {
                parentPanel.setBackgroundColor(surfaceColor);
                ViewGroup.LayoutParams lp = parentPanel.getLayoutParams();
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    parentPanel.setLayoutParams(lp);
                }
                int[] basePad = INITIAL_PADDING.get(parentPanel);
                if (basePad == null) {
                    basePad = new int[]{
                            parentPanel.getPaddingLeft(),
                            parentPanel.getPaddingTop(),
                            parentPanel.getPaddingRight(),
                            parentPanel.getPaddingBottom()
                    };
                    INITIAL_PADDING.put(parentPanel, basePad);
                }
                final int[] pad = basePad;
                ViewCompat.setOnApplyWindowInsetsListener(parentPanel, (v, insets) -> {
                    Insets bars = insets.getInsets(
                            WindowInsetsCompat.Type.systemBars()
                                    | WindowInsetsCompat.Type.displayCutout()
                                    | WindowInsetsCompat.Type.ime());
                    v.setPadding(pad[0] + bars.left, pad[1] + bars.top,
                            pad[2] + bars.right, pad[3] + bars.bottom);
                    return WindowInsetsCompat.CONSUMED;
                });
                ViewCompat.requestApplyInsets(parentPanel);
            }
            if (customPanel != null && customPanel.getVisibility() == View.VISIBLE) {
                ViewGroup.LayoutParams clp = customPanel.getLayoutParams();
                if (clp instanceof LinearLayout.LayoutParams llp) {
                    llp.height = 0;
                    llp.weight = 1f;
                    customPanel.setLayoutParams(llp);
                }
                if (custom != null) {
                    ViewGroup.LayoutParams innerLp = custom.getLayoutParams();
                    if (innerLp != null) {
                        innerLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                        custom.setLayoutParams(innerLp);
                    }
                }
            } else if (contentPanel != null && contentPanel.getVisibility() == View.VISIBLE) {
                ViewGroup.LayoutParams clp = contentPanel.getLayoutParams();
                if (clp instanceof LinearLayout.LayoutParams llp) {
                    llp.height = 0;
                    llp.weight = 1f;
                    contentPanel.setLayoutParams(llp);
                }
            }
            LinearLayout buttons = buttonPanel(ad);
            if (buttons != null) {
                buttons.setPadding(
                        Math.max(buttons.getPaddingLeft(), dp(ctx, 12)),
                        Math.max(buttons.getPaddingTop(), dp(ctx, 8)),
                        Math.max(buttons.getPaddingRight(), dp(ctx, 12)),
                        Math.max(buttons.getPaddingBottom(), dp(ctx, 12))
                );
            }
        }
        FULLSCREEN_ROOTS.put(decor, Boolean.TRUE);
    }

    public static void applyFullscreenIfCustom(AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        View decor = dialog.getWindow().getDecorView();
        if (decor == null || Boolean.TRUE.equals(OPT_OUT_FULLSCREEN.get(decor))) return;
        View customPanel = dialog.findViewById(androidx.appcompat.R.id.customPanel);
        View custom = dialog.findViewById(android.R.id.custom);
        if (customPanel == null || customPanel.getVisibility() != View.VISIBLE
                || !(custom instanceof ViewGroup customGroup) || customGroup.getChildCount() == 0) {
            return;
        }
        if (isProgressOnlyDialog(dialog, customGroup)) return;
        makeFullscreen(dialog);
    }

    private static boolean isProgressOnlyDialog(AlertDialog dialog, ViewGroup root) {
        int[] buttonIds = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL};
        for (int id : buttonIds) {
            Button btn = dialog.getButton(id);
            if (btn != null && btn.getVisibility() == View.VISIBLE) return false;
        }
        boolean[] flags = new boolean[2]; // [0] = hasProgressBar, [1] = hasInteractiveOrScroll
        scanProgressOnly(root, flags);
        return flags[0] && !flags[1];
    }

    private static void scanProgressOnly(View view, boolean[] flags) {
        if (view == null || flags[1]) return;
        if (view instanceof ProgressBar) {
            flags[0] = true;
        } else if (view instanceof EditText
                || view instanceof CompoundButton
                || view instanceof TabLayout
                || view instanceof RecyclerView
                || view instanceof ListView
                || view instanceof ScrollView
                || view instanceof NestedScrollView
                || view instanceof SeekBar
                || view instanceof RadioGroup
                || view instanceof Button) {
            flags[1] = true;
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                scanProgressOnly(group.getChildAt(i), flags);
                if (flags[1]) return;
            }
        }
    }

    private static int resolveSurfaceColor(Context context) {
        TypedValue tv = new TypedValue();
        if (context != null && context.getTheme().resolveAttribute(
                com.google.android.material.R.attr.colorSurface, tv, true)) {
            if (tv.resourceId != 0) {
                return context.getColor(tv.resourceId);
            }
            return tv.data;
        }
        return Color.WHITE;
    }

    public static void keepButtonsHorizontal(AlertDialog dialog) {
        if (dialog == null) return;
        View decor = dialog.getWindow() == null ? null : dialog.getWindow().getDecorView();
        if (decor == null) return;
        applyFullscreenIfCustom(dialog);
        LinearLayout panel = buttonPanel(dialog);
        if (panel instanceof ButtonBarLayout bar) {
            bar.setAllowStacking(false);
        }
        decor.post(() -> applyResponsiveDialogButtons(dialog));
        View.OnLayoutChangeListener oldListener = BUTTON_BAR_LISTENERS.remove(decor);
        if (oldListener != null) {
            decor.removeOnLayoutChangeListener(oldListener);
        }
        View.OnLayoutChangeListener newListener = (v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol)) {
                v.post(() -> applyResponsiveDialogButtons(dialog));
            }
        };
        BUTTON_BAR_LISTENERS.put(decor, newListener);
        decor.addOnLayoutChangeListener(newListener);
    }

    private static void applyResponsiveDialogButtons(AlertDialog dialog) {
        LinearLayout panel = buttonPanel(dialog);
        if (panel == null) return;
        try {
            Context context = panel.getContext();
            if (panel instanceof ButtonBarLayout bar) {
                // Disable ButtonBarLayout auto-stacking unconditionally so later
                // measure passes never override our orientation behind our back.
                bar.setAllowStacking(false);
            }

            int panelWidth = panel.getWidth();
            if (panelWidth <= 0 && panel.getParent() instanceof View parentView) {
                panelWidth = parentView.getWidth();
            }
            int availWidth = panelWidth - dp(context, 16);
            if (availWidth <= 0) return;

            int[] buttonIds = {AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE};
            List<Button> visibleButtons = new ArrayList<>(3);
            for (int id : buttonIds) {
                Button btn = dialog.getButton(id);
                if (btn != null && btn.getVisibility() == View.VISIBLE) {
                    // Dialog styles may use a smaller visual button; retain its
                    // insets while providing the standard minimum touch target.
                    btn.setMinHeight(Math.max(btn.getMinHeight(), dp(context, 48)));
                    btn.setMinimumHeight(Math.max(btn.getMinimumHeight(), dp(context, 48)));
                    visibleButtons.add(btn);
                }
            }
            if (visibleButtons.isEmpty()) return;

            int count = visibleButtons.size();
            int sidePad = count >= 3 ? dp(context, 8) : dp(context, 12);
            int sideMargin = count >= 3 ? dp(context, 2) : dp(context, 4);
            int marginGap = sideMargin * 2;
            int totalNeeded = 0;
            int minBtnW = dp(context, 48);
            for (int i = 0; i < count; i++) {
                Button btn = visibleButtons.get(i);
                CharSequence txt = btn.getText();
                float textW = txt == null ? 0f : btn.getPaint().measureText(txt, 0, txt.length());
                totalNeeded += Math.max(minBtnW, (int) Math.ceil(textW) + (sidePad * 2));
                if (i > 0) totalNeeded += marginGap;
            }

            boolean fitsOneRow = totalNeeded <= availWidth;
            boolean fullscreen = isFullscreenRoot(panel);
            if (fullscreen) {
                panel.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 12));
            } else {
                panel.setPadding(dp(context, 8), dp(context, 4), dp(context, 8), dp(context, 8));
            }

            Button neutralBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            boolean hasVisibleNeutral = neutralBtn != null && neutralBtn.getVisibility() == View.VISIBLE;
            boolean keepNeutralSpacer = fitsOneRow && hasVisibleNeutral && count >= 2
                    && (availWidth - totalNeeded) >= dp(context, 16);
            boolean spacerRestored = false;

            for (int i = 0; i < panel.getChildCount(); i++) {
                View child = panel.getChildAt(i);
                if (!(child instanceof Button)) {
                    if (keepNeutralSpacer && !spacerRestored) {
                        spacerRestored = true;
                        child.setVisibility(View.VISIBLE);
                        ViewGroup.LayoutParams lp = child.getLayoutParams();
                        if (lp instanceof LinearLayout.LayoutParams llp) {
                            llp.weight = 1f;
                            llp.width = 0;
                            child.setLayoutParams(llp);
                        }
                    } else {
                        child.setVisibility(View.GONE);
                        ViewGroup.LayoutParams lp = child.getLayoutParams();
                        if (lp instanceof LinearLayout.LayoutParams llp) {
                            llp.weight = 0;
                            llp.width = 0;
                            child.setLayoutParams(llp);
                        }
                    }
                }
            }

            if (fitsOneRow) {
                panel.setOrientation(LinearLayout.HORIZONTAL);
                panel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                for (Button btn : visibleButtons) {
                    btn.setMaxLines(1);
                    btn.setEllipsize(TextUtils.TruncateAt.END);
                    btn.setPadding(sidePad, btn.getPaddingTop(), sidePad, btn.getPaddingBottom());
                    btn.setMinWidth(minBtnW);
                    btn.setMinimumWidth(minBtnW);
                    ViewGroup.LayoutParams lp = btn.getLayoutParams();
                    if (lp instanceof LinearLayout.LayoutParams llp) {
                        llp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        llp.weight = 0;
                        llp.leftMargin = sideMargin;
                        llp.rightMargin = sideMargin;
                        llp.topMargin = 0;
                        llp.bottomMargin = 0;
                        btn.setLayoutParams(llp);
                    }
                }
            } else {
                panel.setOrientation(LinearLayout.VERTICAL);
                panel.setGravity(Gravity.END);
                for (Button btn : visibleButtons) {
                    btn.setMaxLines(2);
                    btn.setEllipsize(TextUtils.TruncateAt.END);
                    btn.setPadding(dp(context, 14), btn.getPaddingTop(), dp(context, 14), btn.getPaddingBottom());
                    btn.setMinWidth(minBtnW);
                    btn.setMinimumWidth(minBtnW);
                    ViewGroup.LayoutParams lp = btn.getLayoutParams();
                    if (lp instanceof LinearLayout.LayoutParams llp) {
                        llp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        llp.weight = 0;
                        llp.leftMargin = 0;
                        llp.rightMargin = 0;
                        llp.topMargin = dp(context, 2);
                        llp.bottomMargin = dp(context, 2);
                        btn.setLayoutParams(llp);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static int dp(Context context, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    /** The row that holds the action buttons, found via any visible button's parent. */
    private static LinearLayout buttonPanel(AlertDialog dialog) {
        View positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null && positive.getParent() instanceof LinearLayout p) return p;
        View negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (negative != null && negative.getParent() instanceof LinearLayout p2) return p2;
        View neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutral != null && neutral.getParent() instanceof LinearLayout p3) return p3;
        return null;
    }

    /**
     * Shows the dialog with its buttons pinned to a single horizontal row (see
     * {@link #keepButtonsHorizontal}). Dialogs shown through this helper never
     * end up with a vertical, scroll-requiring button bar.
     */
    public void styleAlertDialog(AlertDialog ad) {
        AppExecutors.runOnUiIfAlive(context, () -> {
            ad.show();
            keepButtonsHorizontal(ad);
        });
    }

    /**
     * Starts a directory picker and hands the result to the given launcher.
     */
    // Anchored at the host bottom bar when the host has one (MainActivity);
    // hosts without one fall through to MpFeedback's unanchored path.
    private static void feedback(Activity activity, @androidx.annotation.StringRes int messageRes) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        MpFeedback.show(activity, activity.getString(messageRes), activity.findViewById(R.id.bottomBar));
    }

    public void pickDirectory(AppCompatActivity activity, TextInputEditText outputPathInput,
            ActivityResultLauncher<Intent> launcher) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        try {
            launcher.launch(intent);
        } catch (ActivityNotFoundException e) {
            feedback(activity, R.string.dialog_enter_output_path_manually);
        }
    }

    private static String getPathFromTreeUri(Uri treeUri) {
        if (treeUri == null) return null;
        if ("content".equals(treeUri.getScheme())) {
            // Best-effort: some providers expose a path via getData()
            return treeUri.getPath();
        }
        return treeUri.getPath();
    }
}
