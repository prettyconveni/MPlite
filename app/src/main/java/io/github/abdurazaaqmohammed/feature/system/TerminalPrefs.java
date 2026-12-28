package io.github.abdurazaaqmohammed.feature.system;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

import java.util.Properties;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry;

/**
 * Persistent preferences and built-in color schemes for {@link TerminalActivity}
 * and {@link ShellScriptLaunchDialog}.
 */
public final class TerminalPrefs {

    private static final String PREF_NAME = "mp_terminal_prefs";
    private static final String KEY_FONT_SIZE_SP = "font_size_sp";
    private static final String KEY_THEME_ID = "theme_id";
    private static final String KEY_CURSOR_STYLE = "cursor_style";
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    private static final String KEY_SHOW_EXTRA_KEYS = "show_extra_keys";
    private static final String KEY_SHOW_INPUT_BAR_TERM = "show_input_bar_term";

    private static final String PREFIX_SCRIPT_ARGS = "script_args_";
    private static final String PREFIX_SCRIPT_ENV = "script_env_";
    private static final String PREFIX_SCRIPT_MODE = "script_mode_";
    private static final String PREFIX_SCRIPT_INTERP = "script_interp_";
    private static final String PREFIX_SCRIPT_KEEP = "script_keep_";

    public static final String MODE_AUTO = "auto";
    public static final String MODE_ROOT = "root";
    public static final String MODE_SHIZUKU = "shizuku";
    public static final String MODE_STANDARD = "standard";

    public static final String INTERP_AUTO = "auto";
    public static final String INTERP_SH = "/system/bin/sh";
    public static final String INTERP_BASH = "bash";
    public static final String INTERP_ASH = "ash";
    public static final String INTERP_MKSH = "mksh";
    public static final String INTERP_DIRECT = "direct";

    public static final String THEME_FOLLOW_APP = "follow_app";

    public static final class ThemeSpec {
        public final String id;
        public final String name;
        public final int bg;
        public final int surface;
        public final int surfaceVariant;
        public final int fg;
        public final int fgMuted;
        public final int accent;
        public final int onAccent;
        public final int accentContainer;
        public final int onAccentContainer;
        public final int errorBg;
        public final int errorFg;
        public final int successBg;
        public final int successFg;
        public final int infoBg;
        public final int infoFg;
        public final int cursor;
        public final int divider;
        public final boolean lightStatusBar;
        public final boolean followsAppTheme;
        public final String[] ansi16;

        ThemeSpec(String id, String name, int bg, int surface, int surfaceVariant,
                  int fg, int fgMuted, int accent, int cursor, int divider,
                  boolean lightStatusBar, String[] ansi16) {
            this(id, name, bg, surface, surfaceVariant, fg, fgMuted, accent,
                    contrastOn(accent),
                    defaultAccentContainer(accent, lightStatusBar, surfaceVariant),
                    defaultOnAccentContainer(accent, lightStatusBar, fg),
                    lightStatusBar ? 0xFFFFDAD6 : 0xFF5C1A1D,
                    lightStatusBar ? 0xFF93000A : 0xFFFFB4AB,
                    lightStatusBar ? 0xFFD1FAE5 : 0xFF143D28,
                    lightStatusBar ? 0xFF065F46 : 0xFF86EFAC,
                    lightStatusBar ? 0xFFDBEAFE : 0xFF1E325C,
                    lightStatusBar ? 0xFF1E40AF : 0xFF93C5FD,
                    cursor, divider, lightStatusBar, false, ansi16);
        }

        ThemeSpec(String id, String name, int bg, int surface, int surfaceVariant,
                  int fg, int fgMuted, int accent, int onAccent,
                  int accentContainer, int onAccentContainer,
                  int errorBg, int errorFg, int successBg, int successFg,
                  int infoBg, int infoFg, int cursor, int divider,
                  boolean lightStatusBar, boolean followsAppTheme, String[] ansi16) {
            this.id = id;
            this.name = name;
            this.bg = bg;
            this.surface = surface;
            this.surfaceVariant = surfaceVariant;
            this.fg = fg;
            this.fgMuted = fgMuted;
            this.accent = accent;
            this.onAccent = onAccent;
            this.accentContainer = accentContainer;
            this.onAccentContainer = onAccentContainer;
            this.errorBg = errorBg;
            this.errorFg = errorFg;
            this.successBg = successBg;
            this.successFg = successFg;
            this.infoBg = infoBg;
            this.infoFg = infoFg;
            this.cursor = cursor;
            this.divider = divider;
            this.lightStatusBar = lightStatusBar;
            this.followsAppTheme = followsAppTheme;
            this.ansi16 = ansi16;
        }

        public static int contrastOn(int bg) {
            return ColorUtils.calculateLuminance(bg) > 0.45 ? 0xFF111318 : 0xFFFFFFFF;
        }

        private static int defaultAccentContainer(int accent, boolean light, int fallbackSurface) {
            return ColorUtils.blendARGB(fallbackSurface, accent, light ? 0.22f : 0.28f);
        }

        private static int defaultOnAccentContainer(int accent, boolean light, int fg) {
            return light ? ColorUtils.blendARGB(fg, accent, 0.25f) : fg;
        }

        @NonNull
        public Properties toTermuxProperties() {
            Properties p = new Properties();
            p.setProperty("background", toHex(bg));
            p.setProperty("foreground", toHex(fg));
            p.setProperty("cursor", toHex(cursor));
            for (int i = 0; i < ansi16.length && i < 16; i++) {
                p.setProperty("color" + i, ansi16[i]);
            }
            return p;
        }

        private static String toHex(int color) {
            return String.format("#%06X", color & 0x00FFFFFF);
        }
    }

    private static final String[] DARK_ANSI_DEFAULT = new String[]{
            "#151821", "#FF6B7A", "#69DB7C", "#FFD166",
            "#74B9FF", "#C792EA", "#67E8F9", "#D4DAE8",
            "#8E96AB", "#FF8793", "#8CE99A", "#FFE08A",
            "#8CC8FF", "#D8B4FE", "#8EEFFF", "#F5F7FA"
    };

    private static final String[] LIGHT_ANSI_DEFAULT = new String[]{
            "#24292F", "#CF222E", "#116329", "#9A6700",
            "#0969DA", "#8250DF", "#1B7C83", "#6E7781",
            "#57606A", "#A40E26", "#1A7F37", "#BF8700",
            "#218BFF", "#A475F9", "#3192AA", "#4B5563"
    };

    public static final ThemeSpec[] THEMES = new ThemeSpec[]{
            new ThemeSpec(
                    "tokyo_night", "Tokyo Night",
                    0xFF1A1B26, 0xFF16161E, 0xFF24283B,
                    0xFFD8E0FF, 0xFFA5B1D8, 0xFF7AA2F7, 0xFFD8E0FF, 0xFF333952,
                    false,
                    new String[]{
                            "#15161E", "#F7768E", "#9ECE6A", "#E0AF68",
                            "#7AA2F7", "#BB9AF7", "#7DCFFF", "#C8D0F0",
                            "#8690B8", "#FF8BA0", "#B0DD80", "#F0C37C",
                            "#92B4FF", "#CFAEFF", "#96DBFF", "#EDF0FF"
                    }
            ),
            new ThemeSpec(
                    "one_dark", "One Dark Pro",
                    0xFF1E2127, 0xFF181A1F, 0xFF282C34,
                    0xFFD0D7E2, 0xFFA3AAB8, 0xFF61AFEF, 0xFF528BFF, 0xFF3A404C,
                    false,
                    new String[]{
                            "#1E2127", "#E06C75", "#98C379", "#E5C07B",
                            "#61AFEF", "#C678DD", "#56B6C2", "#D0D7E2",
                            "#8B92A0", "#EF7D86", "#AAD38C", "#F0CE8E",
                            "#7CC0FF", "#D890EE", "#70C9D4", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "dracula", "Dracula",
                    0xFF21222C, 0xFF191A21, 0xFF282A36,
                    0xFFF8F8F2, 0xFFA6AED0, 0xFFBD93F9, 0xFFF8F8F2, 0xFF424568,
                    false,
                    new String[]{
                            "#21222C", "#FF5555", "#50FA7B", "#F1FA8C",
                            "#BD93F9", "#FF79C6", "#8BE9FD", "#F8F8F2",
                            "#94A0C8", "#FF6E6E", "#69FF94", "#FFFFA5",
                            "#D6ACFF", "#FF92DF", "#A4FFFF", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "matrix", "Matrix OLED",
                    0xFF000000, 0xFF0A0F0A, 0xFF122014,
                    0xFFB4FFB4, 0xFF7FD088, 0xFF00E676, 0xFF00E676, 0xFF214025,
                    false,
                    new String[]{
                            "#000000", "#FF5252", "#00E676", "#FFD740",
                            "#40C4FF", "#E040FB", "#18FFFF", "#C8F7D4",
                            "#5FA868", "#FF8A80", "#69F0AE", "#FFE57F",
                            "#80D8FF", "#EA80FC", "#84FFFF", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "paper_light", "Paper Light",
                    0xFFF8F9FA, 0xFFEEF1F5, 0xFFE2E6EE,
                    0xFF1F2328, 0xFF59636E, 0xFF0969DA, 0xFF0969DA, 0xFFD0D7DE,
                    true,
                    LIGHT_ANSI_DEFAULT
            )
    };

    private TerminalPrefs() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static float getFontSizeSp(Context ctx) {
        float v = prefs(ctx).getFloat(KEY_FONT_SIZE_SP, 12.5f);
        return Math.max(8f, Math.min(24f, v));
    }

    public static void setFontSizeSp(Context ctx, float sp) {
        prefs(ctx).edit().putFloat(KEY_FONT_SIZE_SP, Math.max(8f, Math.min(24f, sp))).apply();
    }

    public static boolean isFollowAppTheme(Context ctx) {
        String id = prefs(ctx).getString(KEY_THEME_ID, THEME_FOLLOW_APP);
        return id == null || id.isEmpty() || THEME_FOLLOW_APP.equals(id);
    }

    @NonNull
    public static ThemeSpec followApp(@NonNull Context ctx) {
        boolean dark = ThemeRegistry.isDarkTheme(ctx);
        boolean pureBlack = ThemeRegistry.isPureBlackTheme(ctx);
        int bgFallback = pureBlack ? 0xFF000000 : (dark ? 0xFF0E1015 : 0xFFFFFFFF);
        int surfaceFallback = pureBlack ? 0xFF0A0A0A : (dark ? 0xFF1C1E24 : 0xFFEEEDF4);
        int surfaceVarFallback = pureBlack ? 0xFF1A1A1A : (dark ? 0xFF282A31 : 0xFFE2E2E9);
        int fgFallback = dark ? 0xFFE6E8F0 : 0xFF1A1B21;
        int fgMutedFallback = dark ? 0xFFA6ADC8 : 0xFF45464F;
        int accentFallback = dark ? 0xFFB2C5FF : 0xFF495D92;
        int outlineFallback = dark ? 0xFF3E4250 : 0xFFC5C6D0;

        int bg = pureBlack ? 0xFF000000
                : MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerLowest, bgFallback);
        int surface = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainer, surfaceFallback);
        int surfaceVariant = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh, surfaceVarFallback);
        int fg = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, fgFallback);
        int fgMuted = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, fgMutedFallback);
        int accent = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimary, accentFallback);
        int onAccent = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnPrimary, ThemeSpec.contrastOn(accent));
        if (ColorUtils.calculateContrast(onAccent, accent) < 3.0) {
            onAccent = ThemeSpec.contrastOn(accent);
        }
        int accentContainer = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorPrimaryContainer,
                ColorUtils.blendARGB(surfaceVariant, accent, dark ? 0.28f : 0.22f));
        int onAccentContainer = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnPrimaryContainer,
                ThemeSpec.contrastOn(accentContainer));
        int errorBg = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorErrorContainer,
                dark ? 0xFF5C1A1D : 0xFFFFDAD6);
        int errorFg = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnErrorContainer,
                dark ? 0xFFFFB4AB : 0xFF93000A);
        int divider = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, outlineFallback);
        int successBg = dark ? 0xFF143D28 : 0xFFD1FAE5;
        int successFg = dark ? 0xFF86EFAC : 0xFF065F46;
        int infoBg = dark ? 0xFF1E325C : 0xFFDBEAFE;
        int infoFg = dark ? 0xFF93C5FD : 0xFF1E40AF;

        String label;
        try {
            label = ctx.getString(R.string.terminal_theme_follow_app);
        } catch (Throwable ignored) {
            label = "Follow app theme";
        }
        return new ThemeSpec(
                THEME_FOLLOW_APP, label,
                bg, surface, surfaceVariant,
                fg, fgMuted, accent, onAccent,
                accentContainer, onAccentContainer,
                errorBg, errorFg, successBg, successFg, infoBg, infoFg,
                accent, divider, !dark, true,
                dark ? DARK_ANSI_DEFAULT : LIGHT_ANSI_DEFAULT
        );
    }

    @NonNull
    public static ThemeSpec[] getAvailableThemes(@NonNull Context ctx) {
        ThemeSpec[] out = new ThemeSpec[THEMES.length + 1];
        out[0] = followApp(ctx);
        System.arraycopy(THEMES, 0, out, 1, THEMES.length);
        return out;
    }

    @NonNull
    public static ThemeSpec getTheme(Context ctx) {
        String id = prefs(ctx).getString(KEY_THEME_ID, THEME_FOLLOW_APP);
        if (id == null || id.isEmpty() || THEME_FOLLOW_APP.equals(id)) {
            return followApp(ctx);
        }
        for (ThemeSpec t : THEMES) {
            if (t.id.equals(id)) return t;
        }
        return followApp(ctx);
    }

    public static void setThemeId(Context ctx, String id) {
        prefs(ctx).edit().putString(KEY_THEME_ID, id).apply();
    }

    public static int getCursorStyle(Context ctx) {
        int s = prefs(ctx).getInt(KEY_CURSOR_STYLE, 0);
        return (s >= 0 && s <= 2) ? s : 0;
    }

    public static void setCursorStyle(Context ctx, int style) {
        prefs(ctx).edit().putInt(KEY_CURSOR_STYLE, Math.max(0, Math.min(2, style))).apply();
    }

    public static boolean isKeepScreenOn(Context ctx) {
        return prefs(ctx).getBoolean(KEY_KEEP_SCREEN_ON, true);
    }

    public static void setKeepScreenOn(Context ctx, boolean keep) {
        prefs(ctx).edit().putBoolean(KEY_KEEP_SCREEN_ON, keep).apply();
    }

    public static boolean isShowExtraKeys(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHOW_EXTRA_KEYS, true);
    }

    public static void setShowExtraKeys(Context ctx, boolean show) {
        prefs(ctx).edit().putBoolean(KEY_SHOW_EXTRA_KEYS, show).apply();
    }

    public static boolean isShowInputBarInTerminal(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SHOW_INPUT_BAR_TERM, false);
    }

    public static void setShowInputBarInTerminal(Context ctx, boolean show) {
        prefs(ctx).edit().putBoolean(KEY_SHOW_INPUT_BAR_TERM, show).apply();
    }

    private static String scriptKey(String path) {
        return Integer.toHexString(path == null ? 0 : path.hashCode());
    }

    public static String getLastScriptArgs(Context ctx, String scriptPath) {
        return prefs(ctx).getString(PREFIX_SCRIPT_ARGS + scriptKey(scriptPath), "");
    }

    public static String getLastScriptEnv(Context ctx, String scriptPath) {
        return prefs(ctx).getString(PREFIX_SCRIPT_ENV + scriptKey(scriptPath), "");
    }

    @Nullable
    public static String getLastScriptMode(Context ctx, String scriptPath) {
        return prefs(ctx).getString(PREFIX_SCRIPT_MODE + scriptKey(scriptPath), null);
    }

    public static String getLastScriptInterpreter(Context ctx, String scriptPath) {
        return prefs(ctx).getString(PREFIX_SCRIPT_INTERP + scriptKey(scriptPath), INTERP_AUTO);
    }

    public static boolean getLastScriptKeepShell(Context ctx, String scriptPath) {
        return prefs(ctx).getBoolean(PREFIX_SCRIPT_KEEP + scriptKey(scriptPath), false);
    }

    public static void saveScriptLaunchConfig(Context ctx, String scriptPath, String args,
                                              String env, String mode, String interp, boolean keepShell) {
        String k = scriptKey(scriptPath);
        prefs(ctx).edit()
                .putString(PREFIX_SCRIPT_ARGS + k, args != null ? args : "")
                .putString(PREFIX_SCRIPT_ENV + k, env != null ? env : "")
                .putString(PREFIX_SCRIPT_MODE + k, mode != null ? mode : MODE_AUTO)
                .putString(PREFIX_SCRIPT_INTERP + k, interp != null ? interp : INTERP_AUTO)
                .putBoolean(PREFIX_SCRIPT_KEEP + k, keepShell)
                .apply();
    }
}
