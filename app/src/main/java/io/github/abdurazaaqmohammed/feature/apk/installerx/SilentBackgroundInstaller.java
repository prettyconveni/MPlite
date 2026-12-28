// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.mplite.installerx.InstallerXFacade;
import com.mplite.installerx.executor.BinderPackageInstaller;
import com.mplite.installerx.model.AuthorizerMode;
import com.mplite.installerx.model.ContainerType;
import com.mplite.installerx.model.InstallOptions;
import com.mplite.installerx.model.InstallPhase;
import com.mplite.installerx.model.InstallProgress;
import com.mplite.installerx.model.InstallerXException;
import com.mplite.installerx.model.PackageAnalysis;
import com.mplite.installerx.model.VersionStatus;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Runs a silent background APK/Split-APK installation via {@code :installerx-core}
 * using {@code ApplicationContext}, reports live progress via a system notification
 * and Toast, and honors all persisted {@link InstallerXPrefs} options.
 */
public final class SilentBackgroundInstaller {

    static final String CHANNEL_ID = "mplite_silent_install";
    static final String RESULT_CHANNEL_ID = "mplite_silent_install_result";
    private static final long TOAST_KEEPALIVE_MS = 5000L;
    private static final long OVERLAY_DURATION_MS = 3500L;
    private static final AtomicInteger NEXT_NOTIFICATION_ID = new AtomicInteger(42000);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    @Nullable
    private static View sOverlayToastView;
    @Nullable
    private static WindowManager sOverlayWm;
    @Nullable
    private static Runnable sOverlayDismissTask;

    private SilentBackgroundInstaller() {
    }

    public static void dismissHostActivity(@NonNull Activity activity) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            if (activity.isTaskRoot()) {
                activity.finishAndRemoveTask();
            } else {
                activity.finish();
            }
        }
    }

    public static void dismissIfExternalEntry(@NonNull Activity activity) {
        if (activity instanceof io.github.abdurazaaqmohammed.ui.viewer.SharedEntryActivity
                || activity instanceof io.github.abdurazaaqmohammed.feature.apk.SystemPackageInstallerActivity) {
            dismissHostActivity(activity);
        }
    }

    public static void start(@NonNull Activity activity, @NonNull File file) {
        start(activity, file, null);
    }

    public static void start(@NonNull Activity activity,
                             @NonNull File file,
                             @Nullable Runnable onComplete) {
        start(activity, Collections.singletonList(file), onComplete);
    }

    public static void start(@NonNull Activity activity,
                             @NonNull List<File> files,
                             @Nullable Runnable onComplete) {
        if (files.isEmpty()) {
            if (onComplete != null) onComplete.run();
            return;
        }
        final Context appContext = activity.getApplicationContext();
        final String fallbackName = files.get(0).getName();
        final int notifId = NEXT_NOTIFICATION_ID.getAndIncrement();
        final Runnable completeOnce = wrapOnce(onComplete);

        ensureChannels(appContext);
        final boolean acquired = SilentInstallService.acquire(appContext, fallbackName);
        postProgressNotification(appContext, fallbackName,
                appContext.getString(R.string.installerx_analyzing), 0, true);
        showToast(appContext,
                appContext.getString(R.string.installerx_silent_started, fallbackName),
                Toast.LENGTH_SHORT, null);

        dismissHostActivity(activity);

        InstallerXFacade.analyze(appContext, files, new InstallerXFacade.AnalysisCallback() {
            @Override
            public void onSuccess(@NonNull PackageAnalysis analysis) {
                if (analysis.getContainerType() == ContainerType.MODULE_ZIP) {
                    String err = appContext.getString(R.string.installerx_silent_failed,
                            analysis.getAppLabel(),
                            appContext.getString(R.string.installerx_module_requires_interactive));
                    postResultNotification(appContext, notifId, analysis.getAppLabel(), err, null);
                    finishWithToast(appContext, err, acquired);
                    completeOnce.run();
                    return;
                }

                AuthorizerMode mode = InstallerXPrefs.getAuthorizerMode(appContext);
                InstallOptions options = MPliteInstallerXBridge.buildDefaultOptions(
                        appContext,
                        mode,
                        InstallerXPrefs.isAllowDowngrade(appContext)
                                || analysis.getVersionStatus() == VersionStatus.DOWNGRADE,
                        InstallerXPrefs.isAllowTestOnly(appContext) || analysis.isTestOnly(),
                        InstallerXPrefs.isBypassLowTargetSdk(appContext)
                                || (Build.VERSION.SDK_INT >= 34 && analysis.getTargetSdk() > 0 && analysis.getTargetSdk() < 23),
                        InstallerXPrefs.isGrantAllPermissions(appContext),
                        InstallerXPrefs.isDontKillApp(appContext),
                        InstallerXPrefs.isAutoDeleteSource(appContext),
                        InstallerXPrefs.isUninstallFirst(appContext),
                        InstallerXPrefs.isKeepDataOnUninstall(appContext)
                );

                runInstall(appContext, notifId, analysis, options, acquired, completeOnce);
            }

            @Override
            public void onError(@NonNull Throwable error) {
                String detail = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                String msg = appContext.getString(R.string.installerx_silent_failed, fallbackName, detail);
                postResultNotification(appContext, notifId, fallbackName, msg, null);
                finishWithToast(appContext, msg, acquired);
                completeOnce.run();
            }
        });
    }

    /**
     * Hands an already-analyzed package (with user-selected splits and options from
     * {@link InstallerXDialog}) directly to the background notification runner.
     */
    public static void startAnalyzed(@NonNull Context context,
                                     @NonNull PackageAnalysis analysis,
                                     @NonNull InstallOptions options) {
        startAnalyzed(context, analysis, options, null);
    }

    public static void startAnalyzed(@NonNull Context context,
                                     @NonNull PackageAnalysis analysis,
                                     @NonNull InstallOptions options,
                                     @Nullable Runnable onComplete) {
        final Context appContext = context.getApplicationContext();
        final int notifId = NEXT_NOTIFICATION_ID.getAndIncrement();
        final String label = analysis.getAppLabel();
        final Runnable completeOnce = wrapOnce(onComplete);

        ensureChannels(appContext);
        final boolean acquired = SilentInstallService.acquire(appContext, label);
        postProgressNotification(appContext, label,
                appContext.getString(R.string.installerx_phase_preparing), 0, true);
        showToast(appContext,
                appContext.getString(R.string.installerx_silent_started, label),
                Toast.LENGTH_SHORT, null);

        if (context instanceof Activity) {
            dismissIfExternalEntry((Activity) context);
        }

        runInstall(appContext, notifId, analysis, options, acquired, completeOnce);
    }

    @NonNull
    private static Runnable wrapOnce(@Nullable Runnable r) {
        if (r == null) return () -> {};
        AtomicBoolean ran = new AtomicBoolean(false);
        return () -> {
            if (ran.compareAndSet(false, true)) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
        };
    }

    private static void runInstall(@NonNull Context appContext,
                                   int notifId,
                                   @NonNull PackageAnalysis analysis,
                                   @NonNull InstallOptions options,
                                   boolean acquired,
                                   @NonNull Runnable completeOnce) {
        final String label = analysis.getAppLabel();
        postProgressNotification(appContext, label,
                appContext.getString(R.string.installerx_phase_preparing), 0, true);

        AppExecutors.io().execute(() -> {
            AuthorizerMode effective = InstallerXFacade.resolveEffectiveAuthorizer(options.getAuthorizerMode());
            if (effective == AuthorizerMode.SYSTEM) {
                String msg = appContext.getString(R.string.installerx_silent_failed,
                        label, appContext.getString(R.string.installerx_silent_need_privilege));
                postResultNotification(appContext, notifId, label, msg, null);
                finishWithToast(appContext, msg, acquired);
                completeOnce.run();
                return;
            }

            InstallerXFacade.install(appContext, analysis, options, new InstallerXFacade.InstallCallback() {
                private int lastPct = -1;

                @Override
                public void onProgress(@NonNull InstallProgress p) {
                    if (p.getPhase() == InstallPhase.WRITING && p.getTotalBytes() > 0) {
                        int pct = Math.max(0, Math.min(99, Math.round(p.getFraction() * 100f)));
                        if (pct != lastPct && (pct - lastPct >= 5 || pct == 99 || lastPct < 0)) {
                            lastPct = pct;
                            String entry = p.getCurrentEntryName() != null ? p.getCurrentEntryName() : "";
                            String text = appContext.getString(R.string.installerx_phase_writing,
                                    entry,
                                    Formatter.formatShortFileSize(appContext, p.getBytesWritten()),
                                    Formatter.formatShortFileSize(appContext, p.getTotalBytes()))
                                    + " (" + pct + "%)";
                            if (p.getPackageCount() > 1) {
                                String pkg = p.getCurrentPackageName() != null ? p.getCurrentPackageName() : "";
                                text = appContext.getString(R.string.installerx_batch_item_progress,
                                        p.getPackageIndex() + 1, p.getPackageCount(), pkg) + " · " + text;
                            }
                            postProgressNotification(appContext, label, text, pct, false);
                        }
                    } else if (p.getPhase() == InstallPhase.INSTALLING) {
                        String text = appContext.getString(R.string.installerx_phase_installing);
                        if (p.getPackageCount() > 1) {
                            String pkg = p.getCurrentPackageName() != null ? p.getCurrentPackageName() : "";
                            text = appContext.getString(R.string.installerx_batch_item_progress,
                                    p.getPackageIndex() + 1, p.getPackageCount(), pkg) + " · " + text;
                        }
                        postProgressNotification(appContext, label, text, 0, true);
                    }
                }

                @Override
                public void onSuccess() {
                    boolean released = false;
                    try {
                        long expectedCode = analysis.getVersionCode();
                        PackageInfo installed = null;
                        try {
                            installed = appContext.getPackageManager().getPackageInfo(analysis.getPackageName(), 0);
                        } catch (PackageManager.NameNotFoundException ignored) {
                        }
                        long actualCode = installed != null ? getLongVersionCode(installed) : -1L;
                        if (expectedCode > 0 && (installed == null || actualCode != expectedCode)) {
                            String actualText = installed != null
                                    ? formatVersion(installed.versionName, actualCode)
                                    : appContext.getString(R.string.installerx_not_installed);
                            String expectedText = formatVersion(analysis.getVersionName(), expectedCode);
                            String err = appContext.getString(R.string.installerx_silent_verify_mismatch,
                                    label, actualText, expectedText);
                            postResultNotification(appContext, notifId, label, err, null);
                            finishWithToast(appContext, err, acquired);
                            released = true;
                            return;
                        }
                        String msg = appContext.getString(R.string.installerx_silent_success, label);
                        String notifMsg = (installed != null && installed.versionName != null
                                && !installed.versionName.isEmpty())
                                ? msg + " (" + installed.versionName + ")"
                                : msg;
                        Intent launch = appContext.getPackageManager().getLaunchIntentForPackage(analysis.getPackageName());
                        PendingIntent pi = null;
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                flags |= PendingIntent.FLAG_IMMUTABLE;
                            }
                            pi = PendingIntent.getActivity(appContext, notifId, launch, flags);
                        }
                        postResultNotification(appContext, notifId, label, notifMsg, pi);
                        finishWithToast(appContext, msg, acquired);
                        released = true;
                    } finally {
                        if (!released && acquired) {
                            SilentInstallService.release(appContext);
                        }
                        completeOnce.run();
                    }
                }

                @Override
                public void onError(@NonNull Throwable error) {
                    boolean released = false;
                    try {
                        String detail;
                        if (error instanceof InstallerXException
                                && BinderPackageInstaller.ERROR_SYSTEM_CONFIRM_HIJACKED.equals(
                                        ((InstallerXException) error).getErrorCode())) {
                            detail = appContext.getString(R.string.installerx_error_confirm_hijacked);
                        } else {
                            detail = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                        }
                        String msg = appContext.getString(R.string.installerx_silent_failed, label, detail);
                        postResultNotification(appContext, notifId, label, msg, null);
                        finishWithToast(appContext, msg, acquired);
                        released = true;
                    } finally {
                        if (!released && acquired) {
                            SilentInstallService.release(appContext);
                        }
                        completeOnce.run();
                    }
                }
            });
        });
    }

    public static void showInstallResultToast(@NonNull Context context, @NonNull String message) {
        showToast(context.getApplicationContext(), message, Toast.LENGTH_LONG, null);
    }

    private static void finishWithToast(@NonNull Context appContext, @NonNull String message, boolean acquired) {
        if (acquired) {
            SilentInstallService.releaseDelayed(appContext, TOAST_KEEPALIVE_MS);
        }
        showToast(appContext, message, Toast.LENGTH_LONG, null);
    }

    private static void showToast(@NonNull Context appContext,
                                  @NonNull String message,
                                  int duration,
                                  @Nullable Runnable onHidden) {
        Runnable task = () -> {
            if (!isAppInForeground(appContext) && showOverlayToastIfPermitted(appContext, message, duration, onHidden)) {
                return;
            }
            try {
                Context ctx = SilentInstallService.toastContext(appContext);
                Toast toast = Toast.makeText(ctx, message, duration);
                if (onHidden != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    toast.addCallback(new Toast.Callback() {
                        @Override
                        public void onToastHidden() {
                            onHidden.run();
                        }
                    });
                }
                toast.show();
            } catch (Throwable ignored) {
                if (onHidden != null) {
                    onHidden.run();
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            MAIN_HANDLER.post(task);
        }
    }

    private static boolean isAppInForeground(@NonNull Context appContext) {
        try {
            ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(info);
            return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean showOverlayToastIfPermitted(@NonNull Context appContext,
                                                       @NonNull String message,
                                                       int duration,
                                                       @Nullable Runnable onHidden) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appContext)) {
            return false;
        }
        Context overlayContext = appContext;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
                Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
                if (display != null) {
                    overlayContext = appContext.createDisplayContext(display)
                            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                }
            } catch (Throwable ignored) {
                overlayContext = appContext;
            }
        }
        WindowManager wm = (WindowManager) overlayContext.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null && overlayContext != appContext) {
            overlayContext = appContext;
            wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        }
        if (wm == null) return false;
        final WindowManager finalWm = wm;
        try {
            removeOverlayToast(finalWm);

            float density = overlayContext.getResources().getDisplayMetrics().density;
            Context themed = io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry.overlayContext(appContext);
            int toastBg = com.google.android.material.color.MaterialColors.getColor(
                    themed != null ? themed : overlayContext,
                    com.google.android.material.R.attr.colorSurfaceInverse, 0xFF222428);
            int toastFg = com.google.android.material.color.MaterialColors.getColor(
                    themed != null ? themed : overlayContext,
                    com.google.android.material.R.attr.colorOnSurfaceInverse, Color.WHITE);
            toastBg = androidx.core.graphics.ColorUtils.setAlphaComponent(toastBg, 0xEB);
            TextView tv = new TextView(overlayContext);
            tv.setText(message);
            tv.setTextColor(toastFg);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tv.setGravity(Gravity.CENTER);
            int padH = Math.round(20 * density);
            int padV = Math.round(11 * density);
            tv.setPadding(padH, padV, padH, padV);
            tv.setMaxWidth(Math.round(320 * density));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(toastBg);
            bg.setCornerRadius(24 * density);
            tv.setBackground(bg);
            tv.setElevation(6 * density);

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = Math.round(76 * density);

            tv.setAlpha(0f);
            finalWm.addView(tv, lp);
            sOverlayToastView = tv;
            sOverlayWm = finalWm;
            tv.animate().alpha(1f).setDuration(180L).start();

            long showMs = duration == Toast.LENGTH_LONG ? OVERLAY_DURATION_MS : 2000L;
            Runnable dismiss = () -> {
                sOverlayDismissTask = null;
                View current = sOverlayToastView;
                if (current == tv) {
                    tv.animate().alpha(0f).setDuration(220L).withEndAction(() -> {
                        if (sOverlayToastView == tv) {
                            removeOverlayToast(finalWm);
                        }
                        if (onHidden != null) onHidden.run();
                    }).start();
                } else if (onHidden != null) {
                    onHidden.run();
                }
            };
            sOverlayDismissTask = dismiss;
            MAIN_HANDLER.postDelayed(dismiss, showMs);
            return true;
        } catch (Throwable ignored) {
            removeOverlayToast(finalWm);
            return false;
        }
    }

    private static void removeOverlayToast(@NonNull WindowManager wm) {
        if (sOverlayDismissTask != null) {
            MAIN_HANDLER.removeCallbacks(sOverlayDismissTask);
            sOverlayDismissTask = null;
        }
        if (sOverlayToastView != null) {
            WindowManager ownerWm = sOverlayWm != null ? sOverlayWm : wm;
            try {
                ownerWm.removeViewImmediate(sOverlayToastView);
            } catch (Throwable ignored) {
            }
            sOverlayToastView = null;
            sOverlayWm = null;
        }
    }

    private static long getLongVersionCode(@NonNull PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return info.getLongVersionCode();
        }
        //noinspection deprecation
        return info.versionCode;
    }

    private static String formatVersion(String name, long code) {
        String n = (name == null || name.isEmpty()) ? "?" : name;
        return n + " (" + code + ")";
    }

    static void ensureChannels(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.installerx_silent_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        NotificationChannel resultCh = new NotificationChannel(
                RESULT_CHANNEL_ID,
                context.getString(R.string.installerx_silent_result_channel_name),
                NotificationManager.IMPORTANCE_HIGH
        );
        resultCh.setShowBadge(true);
        nm.createNotificationChannel(resultCh);
    }

    private static void postProgressNotification(@NonNull Context context,
                                                 @NonNull String title,
                                                 @NonNull String text,
                                                 int progress,
                                                 boolean indeterminate) {
        SilentInstallService.updateProgressNotification(context, title, text, progress, indeterminate);
    }

    private static void postResultNotification(@NonNull Context context,
                                               int id,
                                               @NonNull String title,
                                               @NonNull String text,
                                               PendingIntent contentIntent) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            NotificationCompat.Builder b = new NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_package)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setOngoing(false)
                    .setAutoCancel(true);
            if (contentIntent != null) {
                b.setContentIntent(contentIntent);
                b.addAction(0, context.getString(R.string.installerx_launch_app), contentIntent);
            }
            nm.notify(id + 10000, b.build());
        } catch (SecurityException ignored) {
        }
    }
}
