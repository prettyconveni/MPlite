package io.github.abdurazaaqmohammed.feature.files.network;

import android.graphics.Typeface;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.color.MaterialColors;

import java.io.File;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;

/**
 * Sequential, continue-on-error transfer queue for remote sessions. The dialog
 * lists one row per queued item, so a failed entry never hides the ones behind
 * it, and stopping keeps whatever was already transferred.
 */
public final class RemoteTransferQueue {
    private static final int WAITING = 0, RUNNING = 1, DONE = 2, FAILED = 3;

    private final MainActivity activity;
    private final List<Task> tasks = new ArrayList<>();
    private final List<TextView> rows = new ArrayList<>();
    private final List<Integer> originalColors = new ArrayList<>();
    private volatile boolean cancelled;
    private volatile Thread worker;
    private AlertDialog dialog;
    private int failures;

    private RemoteTransferQueue(MainActivity activity) { this.activity = activity; }

    private static final class Task {
        final boolean download;
        final RemoteFile remote;
        final File local;
        int state = WAITING;
        String error;

        Task(boolean download, RemoteFile remote, File local) {
            this.download = download;
            this.remote = remote;
            this.local = local;
        }

        String label() { return download ? remote.getName() : local.getName(); }
    }

    /** Downloads the given remote entries into {@code target}, one queue item each. */
    public static RemoteTransferQueue download(MainActivity activity, List<RemoteFile> sources, File target) {
        RemoteTransferQueue queue = new RemoteTransferQueue(activity);
        for (RemoteFile source : sources) queue.tasks.add(new Task(true, source, target));
        queue.show();
        return queue;
    }

    /** Uploads the given local files into the remote folder, one queue item each. */
    public static RemoteTransferQueue upload(MainActivity activity, RemoteFile folder, List<File> sources) {
        RemoteTransferQueue queue = new RemoteTransferQueue(activity);
        for (File source : sources) queue.tasks.add(new Task(false, folder, source));
        queue.show();
        return queue;
    }

    /** Safely cancels any running transfer and dismisses the dialog to avoid WindowLeaked. */
    public void cancelAndDismiss() {
        cancelled = true;
        Thread w = worker;
        if (w != null) w.interrupt();
        Runnable dismissTask = () -> {
            AlertDialog d = dialog;
            if (d != null && d.isShowing()) {
                try { d.dismiss(); } catch (Exception ignored) { }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissTask.run();
        } else {
            activity.handler.post(dismissTask);
        }
    }

    private void show() {
        if (tasks.isEmpty()) return;
        int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(pad, pad / 2, pad, pad / 2);
        for (Task task : tasks) {
            TextView row = new TextView(activity);
            row.setTextSize(13);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.setPadding(0, pad / 4, 0, pad / 4);
            originalColors.add(row.getCurrentTextColor());
            rows.add(row);
            column.addView(row);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(column);
        for (int i = 0; i < rows.size(); i++) render(i);

        dialog = activity.dialogUtil.getDialogBuilder()
                .setTitle(R.string.remote_queue_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        dialog.setOnShowListener(d -> {
            Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) pos.setEnabled(false);
            Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) {
                neg.setOnClickListener(v -> {
                    cancelled = true;
                    Thread w = worker;
                    if (w != null) w.interrupt();
                    neg.setEnabled(false);
                });
            }
        });
        dialog.setOnDismissListener(d -> {
            cancelled = true;
            Thread w = worker;
            if (w != null) w.interrupt();
        });
        dialog.show();
        worker = new Thread(this::run, "mp-remote-queue");
        worker.setDaemon(true);
        worker.start();
    }

    private void run() {
        for (int i = 0; i < tasks.size(); i++) {
            if (cancelled || Thread.currentThread().isInterrupted()) break;
            Task task = tasks.get(i);
            task.state = RUNNING;
            final int index = i;
            post(() -> render(index));
            try {
                if (task.download) {
                    File destination = new File(task.local, task.remote.getName());
                    RemoteTransfers.download(task.remote.connection.client, task.remote.entry, destination);
                } else {
                    RemoteTransfers.upload(task.remote.connection.client, task.remote.entry.path, task.local);
                }
                task.state = DONE;
            } catch (Exception failure) {
                if (cancelled || failure instanceof InterruptedIOException
                        || Thread.currentThread().isInterrupted()) break;
                failures++;
                task.state = FAILED;
                task.error = failure.getMessage();
            }
            post(() -> render(index));
        }
        final boolean stopped = cancelled || Thread.currentThread().isInterrupted();
        post(() -> finish(stopped));
    }

    private void finish(boolean stopped) {
        if (activity.isDestroyed() || dialog == null || !dialog.isShowing()) return;
        dialog.setTitle(activity.getString(R.string.remote_queue_title) + " ("
                + (stopped ? activity.getString(R.string.remote_queue_cancelled)
                : activity.getString(R.string.remote_queue_summary, tasks.size() - failures, failures)) + ")");
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) pos.setEnabled(true);
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (neg != null) neg.setEnabled(false);
        activity.refreshAllPanes();
    }

    private void render(int index) {
        if (index < 0 || index >= rows.size()) return;
        Task task = tasks.get(index);
        String state;
        switch (task.state) {
            case RUNNING: state = activity.getString(R.string.remote_queue_running); break;
            case DONE: state = activity.getString(R.string.remote_queue_done_item); break;
            case FAILED: state = activity.getString(R.string.remote_queue_failed_item,
                    task.error == null ? "" : task.error); break;
            default: state = activity.getString(R.string.remote_queue_waiting); break;
        }
        TextView row = rows.get(index);
        row.setText("[" + (index + 1) + "/" + tasks.size() + "] " + state + " · " + task.label());
        row.setTypeface(null, task.state == RUNNING ? Typeface.BOLD : Typeface.NORMAL);
        row.setSingleLine(task.state != FAILED);
        if (index < originalColors.size()) {
            int errorColor = MaterialColors.getColor(
                    activity, com.google.android.material.R.attr.colorError, 0xffe53935);
            row.setTextColor(task.state == FAILED ? errorColor : originalColors.get(index));
        }
    }

    private void post(Runnable action) {
        activity.handler.post(() -> {
            if (activity.isDestroyed()) return;
            try { action.run(); } catch (Exception ignored) { }
        });
    }
}
