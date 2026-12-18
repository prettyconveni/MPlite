// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.text.format.Formatter;
import android.widget.Toast;

import androidx.annotation.NonNull;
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
 * and Toast, and immediately finishes the calling share/entry activity.
 */
public final class SilentBackgroundInstaller {

    private static final String CHANNEL_ID = "mplite_silent_install";
    private static final AtomicInteger NEXT_NOTIFICATION_ID = new AtomicInteger(42000);

    private SilentBackgroundInstaller() {
    }

    public static void start(@NonNull Activity activity, @NonNull File file) {
        final Context appContext = activity.getApplicationContext();
        final String fallbackName = file.getName();
        final int notifId = NEXT_NOTIFICATION_ID.getAndIncrement();

        ensureChannel(appContext);
        postProgressNotification(appContext, notifId, fallbackName,
                appContext.getString(R.string.installerx_analyzing), 0, true);
        Toast.makeText(appContext,
                appContext.getString(R.string.installerx_silent_started, fallbackName),
                Toast.LENGTH_SHORT).show();

        // Close the share/entry sheet right away so the user returns to their previous app.
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            activity.finish();
        }

        InstallerXFacade.analyze(appContext, Collections.singletonList(file), new InstallerXFacade.AnalysisCallback() {
            @Override
            public void onSuccess(@NonNull PackageAnalysis analysis) {
                if (analysis.getContainerType() == ContainerType.MODULE_ZIP) {
                    String err = appContext.getString(R.string.installerx_silent_failed,
                            analysis.getAppLabel(), "Module ZIP requires interactive flash");
                    postResultNotification(appContext, notifId, analysis.getAppLabel(), err, null);
                    Toast.makeText(appContext, err, Toast.LENGTH_LONG).show();
                    return;
                }

                final String label = analysis.getAppLabel();
                AuthorizerMode mode = MPliteInstallerXBridge.resolveDefaultAuthorizer(appContext);
                InstallOptions options = MPliteInstallerXBridge.buildDefaultOptions(
                        appContext,
                        mode,
                        analysis.getVersionStatus() == VersionStatus.DOWNGRADE,
                        analysis.isTestOnly(),
                        Build.VERSION.SDK_INT >= 34 && analysis.getTargetSdk() > 0 && analysis.getTargetSdk() < 23,
                        false,
                        false,
                        false,
                        false,
                        false
                );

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
                        String msg = appContext.getString(R.string.installerx_silent_success, label);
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
                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(@NonNull Throwable error) {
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
                        Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show();
                    }
                });
            }

            @Override
            public void onError(@NonNull Throwable error) {
                String detail = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                String msg = appContext.getString(R.string.installerx_silent_failed, fallbackName, detail);
                postResultNotification(appContext, notifId, fallbackName, msg, null);
                Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private static void ensureChannel(@NonNull Context context) {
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
            // POST_NOTIFICATIONS not granted on Android 13+; Toast still reports status.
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
            NotificationCompat.Builder b = new NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_package)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setOngoing(false)
                    .setAutoCancel(true);
            if (contentIntent != null) {
                b.setContentIntent(contentIntent);
            }
            nm.notify(id, b.build());
        } catch (SecurityException ignored) {
        }
    }
}
