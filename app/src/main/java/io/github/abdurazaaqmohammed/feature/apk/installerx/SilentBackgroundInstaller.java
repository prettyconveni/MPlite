// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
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
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;

/**
 * Runs a silent background APK/Split-APK installation via {@code :installerx-core}
 * using {@code ApplicationContext}, reports live progress via a system notification
 * and Toast, and honors all persisted {@link InstallerXPrefs} options.
 */
public final class SilentBackgroundInstaller {

    static final String CHANNEL_ID = "mplite_silent_install";
    static final String RESULT_CHANNEL_ID = "mplite_silent_install_result";
    private static final long TOAST_KEEPALIVE_MS = 4500L;
    private static final AtomicInteger NEXT_NOTIFICATION_ID = new AtomicInteger(42000);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    @Nullable
    private static Toast sLastToast;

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
        final Context appContext = activity.getApplicationContext();
        final String fallbackName = file.getName();
        final int notifId = NEXT_NOTIFICATION_ID.getAndIncrement();

        ensureChannels(appContext);
        SilentInstallService.acquire(appContext, fallbackName);
        postProgressNotification(appContext, notifId, fallbackName,
                appContext.getString(R.string.installerx_analyzing), 0, true);
        showToast(appContext,
                appContext.getString(R.string.installerx_silent_started, fallbackName),
                Toast.LENGTH_SHORT, null);

        dismissHostActivity(activity);

        InstallerXFacade.analyze(appContext, Collections.singletonList(file), new InstallerXFacade.AnalysisCallback() {
            @Override
            public void onSuccess(@NonNull PackageAnalysis analysis) {
                if (analysis.getContainerType() == ContainerType.MODULE_ZIP) {
                    String err = appContext.getString(R.string.installerx_silent_failed,
                            analysis.getAppLabel(), "Module ZIP requires interactive flash");
                    postResultNotification(appContext, notifId, analysis.getAppLabel(), err, null);
                    finishWithToast(appContext, err);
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

                runInstall(appContext, notifId, analysis, options);
            }

            @Override
            public void onError(@NonNull Throwable error) {
                String detail = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                String msg = appContext.getString(R.string.installerx_silent_failed, fallbackName, detail);
                postResultNotification(appContext, notifId, fallbackName, msg, null);
                finishWithToast(appContext, msg);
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
        final Context appContext = context.getApplicationContext();
        final int notifId = NEXT_NOTIFICATION_ID.getAndIncrement();
        final String label = analysis.getAppLabel();

        ensureChannels(appContext);
        SilentInstallService.acquire(appContext, label);
        postProgressNotification(appContext, notifId, label,
                appContext.getString(R.string.installerx_phase_preparing), 0, true);
        showToast(appContext,
                appContext.getString(R.string.installerx_silent_started, label),
                Toast.LENGTH_SHORT, null);

        if (context instanceof Activity) {
            dismissIfExternalEntry((Activity) context);
        }

        runInstall(appContext, notifId, analysis, options);
    }

    private static void runInstall(@NonNull Context appContext,
                                   int notifId,
                                   @NonNull PackageAnalysis analysis,
                                   @NonNull InstallOptions options) {
        final String label = analysis.getAppLabel();
        AuthorizerMode effective = InstallerXFacade.resolveEffectiveAuthorizer(options.getAuthorizerMode());
        if (effective == AuthorizerMode.SYSTEM) {
            String msg = appContext.getString(R.string.installerx_silent_failed,
                    label, appContext.getString(R.string.installerx_silent_need_privilege));
            postResultNotification(appContext, notifId, label, msg, null);
            finishWithToast(appContext, msg);
            return;
        }
        postProgressNotification(appContext, notifId, label,
                appContext.getString(R.string.installerx_phase_preparing), 0, true);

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
                        postProgressNotification(appContext, notifId, label, text, pct, false);
                    }
                } else if (p.getPhase() == InstallPhase.INSTALLING) {
                    postProgressNotification(appContext, notifId, label,
                            appContext.getString(R.string.installerx_phase_installing), 0, true);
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
                                : "not installed";
                        String expectedText = formatVersion(analysis.getVersionName(), expectedCode);
                        String err = appContext.getString(R.string.installerx_silent_verify_mismatch,
                                label, actualText, expectedText);
                        postResultNotification(appContext, notifId, label, err, null);
                        finishWithToast(appContext, err);
                        released = true;
                        return;
                    }
                    String displayLabel = (installed != null && installed.versionName != null
                            && !installed.versionName.isEmpty())
                            ? label + " (" + installed.versionName + ")"
                            : label;
                    String msg = appContext.getString(R.string.installerx_silent_success, displayLabel);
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
                    postResultNotification(appContext, notifId, label, msg, pi);
                    finishWithToast(appContext, msg);
                    released = true;
                } finally {
                    if (!released) {
                        SilentInstallService.release(appContext);
                    }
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
                    finishWithToast(appContext, msg);
                    released = true;
                } finally {
                    if (!released) {
                        SilentInstallService.release(appContext);
                    }
                }
            }
        });
    }

    private static void finishWithToast(@NonNull Context appContext, @NonNull String message) {
        SilentInstallService.releaseDelayed(appContext, TOAST_KEEPALIVE_MS);
        showToast(appContext, message, Toast.LENGTH_LONG,
                () -> SilentInstallService.releaseNowIfIdle(appContext));
    }

    private static void showToast(@NonNull Context appContext,
                                  @NonNull String message,
                                  int duration,
                                  @Nullable Runnable onHidden) {
        Runnable task = () -> {
            try {
                if (sLastToast != null) {
                    sLastToast.cancel();
                    sLastToast = null;
                }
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
                sLastToast = toast;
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
                                                 int id,
                                                 @NonNull String title,
                                                 @NonNull String text,
                                                 int progress,
                                                 boolean indeterminate) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            NotificationCompat.Builder b = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_package)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, progress, indeterminate);
            nm.notify(id, b.build());
        } catch (SecurityException ignored) {
        }
    }

    private static void postResultNotification(@NonNull Context context,
                                               int id,
                                               @NonNull String title,
                                               @NonNull String text,
                                               PendingIntent contentIntent) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.cancel(id);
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
