package io.github.abdurazaaqmohammed.feature.system;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Properties;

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

    public static final class ThemeSpec {
        public final String id;
        public final String name;
        public final int bg;
        public final int surface;
        public final int surfaceVariant;
        public final int fg;
        public final int fgMuted;
        public final int accent;
        public final int cursor;
        public final int divider;
        public final boolean lightStatusBar;
        public final String[] ansi16;

        ThemeSpec(String id, String name, int bg, int surface, int surfaceVariant,
                  int fg, int fgMuted, int accent, int cursor, int divider,
                  boolean lightStatusBar, String[] ansi16) {
            this.id = id;
            this.name = name;
            this.bg = bg;
            this.surface = surface;
            this.surfaceVariant = surfaceVariant;
            this.fg = fg;
            this.fgMuted = fgMuted;
            this.accent = accent;
            this.cursor = cursor;
            this.divider = divider;
            this.lightStatusBar = lightStatusBar;
            this.ansi16 = ansi16;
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

    public static final ThemeSpec[] THEMES = new ThemeSpec[]{
            new ThemeSpec(
                    "tokyo_night", "Tokyo Night",
                    0xFF1A1B26, 0xFF16161E, 0xFF24283B,
                    0xFFC0CAF5, 0xFF787C99, 0xFF7AA2F7, 0xFFC0CAF5, 0xFF292E42,
                    false,
                    new String[]{
                            "#15161E", "#F7768E", "#9ECE6A", "#E0AF68",
                            "#7AA2F7", "#BB9AF7", "#7DCFFF", "#A9B1D6",
                            "#414868", "#F7768E", "#9ECE6A", "#E0AF68",
                            "#7AA2F7", "#BB9AF7", "#7DCFFF", "#C0CAF5"
                    }
            ),
            new ThemeSpec(
                    "one_dark", "One Dark Pro",
                    0xFF1E2127, 0xFF181A1F, 0xFF282C34,
                    0xFFABB2BF, 0xFF7F848E, 0xFF61AFEF, 0xFF528BFF, 0xFF333842,
                    false,
                    new String[]{
                            "#1E2127", "#E06C75", "#98C379", "#D19A66",
                            "#61AFEF", "#C678DD", "#56B6C2", "#ABB2BF",
                            "#5C6370", "#E06C75", "#98C379", "#E5C07B",
                            "#61AFEF", "#C678DD", "#56B6C2", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "dracula", "Dracula",
                    0xFF21222C, 0xFF191A21, 0xFF282A36,
                    0xFFF8F8F2, 0xFF8B93B4, 0xFFBD93F9, 0xFFF8F8F2, 0xFF383A59,
                    false,
                    new String[]{
                            "#21222C", "#FF5555", "#50FA7B", "#F1FA8C",
                            "#BD93F9", "#FF79C6", "#8BE9FD", "#F8F8F2",
                            "#6272A4", "#FF6E6E", "#69FF94", "#FFFFA5",
                            "#D6ACFF", "#FF92DF", "#A4FFFF", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "matrix", "Matrix OLED",
                    0xFF000000, 0xFF0A0F0A, 0xFF122014,
                    0xFF9BFF9B, 0xFF4D8A55, 0xFF00E676, 0xFF00E676, 0xFF1A331D,
                    false,
                    new String[]{
                            "#000000", "#FF5252", "#00E676", "#FFD740",
                            "#40C4FF", "#E040FB", "#18FFFF", "#B9F6CA",
                            "#335C38", "#FF8A80", "#69F0AE", "#FFE57F",
                            "#80D8FF", "#EA80FC", "#84FFFF", "#FFFFFF"
                    }
            ),
            new ThemeSpec(
                    "paper_light", "Paper Light",
                    0xFFF8F9FA, 0xFFEEF1F5, 0xFFE2E6EE,
                    0xFF1F2328, 0xFF59636E, 0xFF0969DA, 0xFF0969DA, 0xFFD0D7DE,
                    true,
                    new String[]{
                            "#24292F", "#CF222E", "#116329", "#9A6700",
                            "#0969DA", "#8250DF", "#1B7C83", "#6E7781",
                            "#57606A", "#A40E26", "#1A7F37", "#BF8700",
                            "#218BFF", "#A475F9", "#3192AA", "#8C959F"
                    }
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

    @NonNull
    public static ThemeSpec getTheme(Context ctx) {
        String id = prefs(ctx).getString(KEY_THEME_ID, THEMES[0].id);
        for (ThemeSpec t : THEMES) {
            if (t.id.equals(id)) return t;
        }
        return THEMES[0];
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
