package io.github.abdurazaaqmohammed.feature.files.network;

import io.github.abdurazaaqmohammed.feature.ftp.FTPFileWrapper;
import io.github.abdurazaaqmohammed.feature.ftp.FtpProfile;
import io.github.abdurazaaqmohammed.ui.main.RemoteFilesArrayAdapter;

import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;

import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.main.MainFilesArrayAdapter;
import io.github.abdurazaaqmohammed.data.prefs.SidebarPins;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.util.io.SafFile;
import io.github.abdurazaaqmohammed.util.io.SafFs;
import io.github.codehasan.colorpicker.extensions.Extensions;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

public final class NetworkController {
    private final MainActivity activity;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Set<RemoteClient> clients = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean closed;
    private Runnable pendingConnection;
    private NetworkConnectionsDialog connections;
    private volatile RemoteTransferQueue activeTransferQueue;
    private final ConcurrentHashMap<String, RemoteSpace.Report> spaceReports = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> spaceCheckTimes = new ConcurrentHashMap<>();
    private final ActivityResultLauncher<String> localPermission;
    /** Registered here, before STARTED; a dialog cannot register it lazily on click. */
    private final ActivityResultLauncher<String[]> privateKeyPicker;
    private Consumer<PrivateKeyImporter.Result> keyImportCallback;

    public NetworkController(MainActivity activity) {
        this.activity = activity;
        localPermission = activity.registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            Runnable pending = pendingConnection;
            pendingConnection = null;
            if (closed || activity.isDestroyed()) return;
            if (granted) { if (pending != null) pending.run(); }
            else feedback( R.string.network_permission_denied);
        });
        // "*/*" deliberately: OpenSSH private keys often have no suffix, so no extension filter.
        privateKeyPicker = activity.registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            Consumer<PrivateKeyImporter.Result> callback = keyImportCallback;
            keyImportCallback = null;
            if (uri == null || callback == null || closed || activity.isDestroyed()) return;
            AppExecutors.io().execute(() -> {
                try {
                    PrivateKeyImporter.Result result = new PrivateKeyImporter(activity).read(uri);
                    activity.handler.post(() -> {
                        if (!closed && !activity.isDestroyed()) callback.accept(result);
                    });
                } catch (PrivateKeyImporter.TooLargeException e) {
                    activity.handler.post(() -> {
                        if (!closed && !activity.isDestroyed())
                            feedback( R.string.network_sftp_key_import_too_large);
                    });
                } catch (Exception e) {
                    activity.handler.post(() -> {
                        if (!closed && !activity.isDestroyed())
                            feedback( R.string.network_sftp_key_import_failed);
                    });
                }
            });
        });
    }

    public void cleanupStaleStagingFolders() {
        if (activity == null || activity.getBaseContext() == null) return;
        File cacheDir = activity.getCacheDir();
        if (cacheDir != null) cleanupStaleStagingFolders(cacheDir);
    }

    private static void cleanupStaleStagingFolders(File cacheDir) {
        if (cacheDir == null) return;
        AppExecutors.io().execute(() -> deleteStaleStagingFoldersSync(cacheDir));
    }

    private static void deleteStaleStagingFoldersSync(File cacheDir) {
        if (cacheDir == null) return;
        File[] children = cacheDir.listFiles();
        if (children == null) return;
        long cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24);
        for (File child : children) {
            if (child == null || !child.getName().startsWith("network_")) continue;
            long modified = child.lastModified();
            if (modified > 0L && modified < cutoff) {
                try { FileUtils.deleteTree(child, null); } catch (Exception ignored) {}
            }
        }
    }

    private void feedback(CharSequence message) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        MpFeedback.show(activity, message, activity.findViewById(R.id.bottomBar));
    }

    private void feedback(@androidx.annotation.StringRes int resId) {
        feedback(activity.getString(resId));
    }

    /** Opens the private key document picker and delivers the imported contents on the UI thread. */
    public void choosePrivateKey(Consumer<PrivateKeyImporter.Result> onPicked) {
        if (closed) return;
        keyImportCallback = onPicked;
        privateKeyPicker.launch(new String[]{"*/*"});
    }

    public void showConnections() { showConnectionDialog("ftp"); }

    public void showConnectionDialog(String protocol) {
        if (closed) return;
        if (connections == null || !connections.isShowing()) connections = new NetworkConnectionsDialog(activity, this);
        connections.show(protocol);
    }

    /** Compatibility entry point: discovery is part of the SMB tab, not another dialog. */
    public void showDiscovery() { showConnectionDialog("smb"); }

    public void withLocalNetworkPermission(Runnable action) {
        if (closed) return;
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(activity,
                NetworkAccess.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            boolean alreadyRequested = pendingConnection != null;
            pendingConnection = action;
            if (!alreadyRequested) localPermission.launch(NetworkAccess.PERMISSION);
            return;
        }
        action.run();
    }

    public void withPermissionForAddress(String address, Runnable action) {
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(activity,
                NetworkAccess.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            boolean[] local = {false};
            runOperation(activity.getString(R.string.connect), () -> local[0] = NetworkAccess.requiresPermission(address),
                    () -> { if (local[0]) withLocalNetworkPermission(action); else action.run(); });
        } else if (!closed) action.run();
    }

    public void loadSaved(Consumer<List<NetworkProfile>> loaded) {
        if (closed) return;
        try {
            AppExecutors.io().execute(() -> {
                if (closed) return;
                try {
                    List<NetworkProfile> profiles = new NetworkProfileStore(activity).load();
                    activity.handler.post(() -> {
                        if (!closed && !activity.isDestroyed()) loaded.accept(profiles);
                    });
                } catch (Exception e) { showError(e); }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void persist(NetworkProfile profile, boolean pin) throws Exception {
        persist(profile, pin, false);
    }

    private void persist(NetworkProfile profile, boolean pin, boolean learnedHostKey) throws Exception {
        new NetworkProfileStore(activity).put(profile, learnedHostKey);
        spaceReports.remove(profile.pinId());
        if (profile.previousName != null) spaceReports.remove(profile.protocol + ":" + profile.previousName);
        if (pin) SidebarPins.add(activity, profile.pinId());
        else SidebarPins.remove(activity, profile.pinId());
    }

    public void save(NetworkProfile profile, boolean pin, Runnable onSuccess) {
        runOperation(activity.getString(R.string.save), () -> persist(profile, pin), () -> {
            activity.refreshSidebarAsync(activity.getSidebarSectionOrder());
            if (onSuccess != null) onSuccess.run();
        });
    }

    public void deleteProfile(NetworkProfile profile, Runnable onSuccess) {
        runOperation(activity.getString(R.string.delete), () -> new NetworkProfileStore(activity).remove(profile), () -> {
            spaceReports.remove(profile.pinId());
            activity.refreshSidebarAsync(activity.getSidebarSectionOrder());
            if (onSuccess != null) onSuccess.run();
        });
    }

    public void connectProfile(String pinId, boolean pane1) {
        loadSaved(profiles -> {
            for (NetworkProfile profile : profiles) if (profile.pinId().equals(pinId)) {
                connect(profile, false, false, pane1);
                return;
            }
            feedback( R.string.network_saved_connection_missing);
        });
    }

    public void editProfile(String pinId) {
        loadSaved(profiles -> {
            for (NetworkProfile profile : profiles) if (profile.pinId().equals(pinId)) {
                showConnectionDialog(profile.protocol);
                connections.loadProfile(profile);
                return;
            }
            feedback( R.string.network_saved_connection_missing);
        });
    }

    public void editFtpProfile(String name) {
        for (FtpProfile profile : activity.getFtp().clientProfiles()) {
            if (profile.getName().equals(name)) {
                showConnectionDialog("ftp");
                connections.loadFtpProfile(profile);
                return;
            }
        }
        feedback( R.string.network_saved_connection_missing);
    }

    /** Long-press actions for a remote pane: switch account, reconnect, queue transfers. */
    public void showRemoteActions(RemoteFile folder, RemoteFile[] listing, boolean pane1) {
        if (closed || folder == null) return;
        activity.dialogUtil.getDialogBuilder().setTitle(folder.getName())
                .setItems(new String[]{activity.getString(R.string.remote_switch_connection),
                        activity.getString(R.string.remote_reconnect),
                        activity.getString(R.string.remote_queue_download, localTarget(pane1).getName()),
                        activity.getString(R.string.remote_queue_upload)}, (d, which) -> {
                    if (which == 0) showAccounts(folder, pane1);
                    else if (which == 1) reconnectInPane(folder, pane1);
                    else if (which == 2) promptQueueDownload(folder, listing, pane1);
                    else promptQueueUpload(folder, pane1);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    /** One entry per saved connection; the current protocol is listed first. */
    public void showAccounts(RemoteFile current, boolean pane1) {
        if (closed) return;
        String protocol = current != null && current.connection.profile != null
                ? current.connection.profile.protocol : null;
        loadSaved(profiles -> {
            if (closed) return;
            List<NetworkProfile> items = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (NetworkProfile profile : profiles) {
                boolean same = protocol != null && protocol.equals(profile.protocol);
                String tag = protocol == null || same ? "" : "[" + profile.protocol.toUpperCase(Locale.ROOT) + "] ";
                items.add(profile);
                labels.add(tag + profile.name + "\n" + addressOf(profile));
            }
            if (items.isEmpty()) {
                showConnectionDialog(protocol == null ? "webdav" : protocol);
                return;
            }
            activity.dialogUtil.getDialogBuilder().setTitle(R.string.remote_switch_connection)
                    .setItems(labels.toArray(new String[0]), (d, which) -> connect(items.get(which), false, false, pane1))
                    .setNeutralButton(R.string.remote_manage_connections,
                            (d, w) -> showConnectionDialog(protocol == null ? "webdav" : protocol))
                    .setNegativeButton(android.R.string.cancel, null).show();
        });
    }

    private static String addressOf(NetworkProfile profile) {
        try { return profile.canonicalAddress(); } catch (Exception ignored) { return profile.address; }
    }

    private void reconnectInPane(RemoteFile folder, boolean pane1) {
        RemoteFile[] fresh = {null};
        runOperation(activity.getString(R.string.remote_reconnect), () -> fresh[0] = reconnect(folder),
                () -> { if (fresh[0] != null) activity.loadFolderInPane(fresh[0], pane1, false); });
    }

    /** Downloads a checklist of the current folder into the other pane (or Download). */
    private void promptQueueDownload(RemoteFile folder, RemoteFile[] listing, boolean pane1) {
        if (listing == null || listing.length == 0) return;
        List<String> names = new ArrayList<>();
        for (RemoteFile file : listing)
            names.add(file.getName() + (file.isDirectory() ? " (" + activity.getString(R.string.folder) + ")" : ""));
        boolean[] checked = new boolean[listing.length];
        activity.dialogUtil.getDialogBuilder().setTitle(activity.getString(R.string.remote_queue_download,
                        localTarget(pane1).getAbsolutePath()))
                .setMultiChoiceItems(names.toArray(new String[0]), checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    List<RemoteFile> chosen = new ArrayList<>();
                    for (int i = 0; i < listing.length; i++) if (checked[i]) chosen.add(listing[i]);
                    if (chosen.isEmpty()) return;
                    File target = localTarget(pane1);
                    if (!target.isDirectory() && !target.mkdirs()) {
                        showError(new IOException(activity.getString(R.string.remote_queue_need_local_target)));
                        return;
                    }
                    if (activeTransferQueue != null) activeTransferQueue.cancelAndDismiss();
                    activeTransferQueue = RemoteTransferQueue.download(activity, chosen, target);
                }).show();
    }

    /** Uploads a checklist of the other pane's local files into this remote folder. */
    private void promptQueueUpload(RemoteFile folder, boolean pane1) {
        List<File> sources = new ArrayList<>();
        File[] shown = activity.paneFiles(!pane1);
        if (shown != null) for (File file : shown) {
            if (file instanceof RemoteFile || file instanceof FTPFileWrapper || file instanceof SafFile) continue;
            if (file == null || !file.exists()) continue;
            sources.add(file);
        }
        if (sources.isEmpty()) {
            Extensions.showMessage(activity, R.string.remote_queue_need_local_source);
            return;
        }
        List<String> names = new ArrayList<>();
        for (File file : sources) names.add(file.getName() + (file.isDirectory()
                ? " (" + activity.getString(R.string.folder) + ")" : ""));
        boolean[] checked = new boolean[sources.size()];
        activity.dialogUtil.getDialogBuilder().setTitle(R.string.remote_queue_upload)
                .setMultiChoiceItems(names.toArray(new String[0]), checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    List<File> chosen = new ArrayList<>();
                    for (int i = 0; i < sources.size(); i++) if (checked[i]) chosen.add(sources.get(i));
                    if (!chosen.isEmpty()) {
                        if (activeTransferQueue != null) activeTransferQueue.cancelAndDismiss();
                        activeTransferQueue = RemoteTransferQueue.upload(activity, folder, chosen);
                    }
                }).show();
    }

    /** The opposite pane folder when it is a plain local directory, otherwise Download. */
    private File localTarget(boolean pane1) {
        File opposite = pane1 ? activity.pane2Folder : activity.pane1Folder;
        if (opposite != null && !(opposite instanceof RemoteFile) && !(opposite instanceof FTPFileWrapper)
                && !(opposite instanceof SafFile) && opposite.isDirectory()) return opposite;
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    /** Validates the session before a transfer, reconnecting once when the socket died. */
    private RemoteFile ensureRemote(RemoteFile file) throws Exception {
        try {
            file.connection.client.stat("");
            return file;
        } catch (Exception first) {
            if (!isRetriableRemoteFailure(first) || file.connection.profile == null) throw first;
            RemoteFile fresh = reconnect(file);
            fresh.connection.client.stat("");
            return fresh;
        }
    }

    public void connect(NetworkProfile profile, boolean remember, boolean pin, boolean pane1) {
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(activity,
                NetworkAccess.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            boolean[] local = {false};
            runOperation(activity.getString(R.string.connecting_to, profile.name),
                    () -> local[0] = NetworkAccess.requiresPermission(profile.canonicalAddress()), () -> {
                        if (local[0]) {
                            withLocalNetworkPermission(() -> connectReady(profile, remember, pin, pane1));
                        } else connectReady(profile, remember, pin, pane1);
                    });
            return;
        }
        connectReady(profile, remember, pin, pane1);
    }

    private void connectReady(NetworkProfile profile, boolean remember, boolean pin, boolean pane1) {
        RemoteFile[] root = {null};
        String[] learned = {null};
        String[] corrected = {null};
        boolean[] repinSaved = {false};
        runOperation(activity.getString(R.string.connecting_to, profile.name), () -> {
            RemoteClient client = openVerified(profile, corrected);
            try {
                checkpoint();
                // Record the pinned key before saving, so the stored profile can never
                // describe a key this profile has not actually verified.
                String adopted = adoptHostKey(profile, client);
                learned[0] = adopted;
                // Check a concurrently saved pin before either persistence path can replace it.
                // To deliberately reset a saved key, save the cleared field before connecting.
                if (remember) persist(profile, pin, adopted != null);
                else if (adopted != null) repinSaved[0] = persistFingerprint(profile);
                synchronized (clients) {
                    if (closed) throw new IOException("Connection closed");
                    clients.add(client);
                }
                root[0] = RemoteFile.root(new RemoteFile.Connection(client, profile.canonicalAddress(), profile.pinId(),
                        profile.storageIdentity(), profile));
            } catch (Exception e) { client.close(); throw e; }
        }, () -> {
            activity.loadFolderInPane(root[0], pane1, true);
            if (remember || repinSaved[0]) activity.refreshSidebarAsync(activity.getSidebarSectionOrder());
            showLearnedHostKey(learned[0]);
            if (corrected[0] != null)
                Extensions.showMessage(activity, activity.getString(R.string.network_webdav_endpoint_fixed, corrected[0]));
        });
    }

    /** The collection must exist and be a folder before a pane is handed to it. */
    private static void requireRoot(RemoteClient client) throws IOException {
        RemoteEntry entry = client.stat("");
        if (entry == null || !entry.directory) throw new IOException("Connection root is not a folder");
    }

    /**
     * Opens the profile and verifies its root. AList/OpenList keep the WebDAV
     * collection at {@code /dav} while the web UI lives at {@code /}; entering
     * only the host makes every request answer 401 regardless of credentials,
     * so that one case is retried at {@code /dav} and the address is repaired.
     */
    private RemoteClient openVerified(NetworkProfile profile, String[] corrected) throws Exception {
        // Pick the collection path with a free OPTIONS probe first: OpenList/AList answer
        // OPTIONS as a guest but count every wrong Basic login, and a handful of those
        // lock the whole address out with HTTP 429.
        String candidate = davEndpointCandidate(profile);
        if (candidate != null && WebDavClient.answersWebdav(candidate)
                && !WebDavClient.answersWebdav(profile.address)) {
            profile.address = candidate;
            corrected[0] = candidate;
            candidate = null;
        }
        RemoteClient client = profile.connect();
        try {
            requireRoot(client);
            return client;
        } catch (Exception first) {
            client.close();
            if (candidate == null) throw first;
            NetworkProfile probe = copyOf(profile);
            probe.address = candidate;
            RemoteClient replacement = probe.connect();
            try {
                requireRoot(replacement);
            } catch (Exception stillFailing) {
                replacement.close();
                throw first;
            }
            profile.address = candidate;
            corrected[0] = candidate;
            return replacement;
        }
    }

    /** {@code https://host:5244} becomes {@code https://host:5244/dav}; any other path is left alone. */
    private static String davEndpointCandidate(NetworkProfile profile) {
        if (profile == null || !"webdav".equals(profile.protocol)) return null;
        okhttp3.HttpUrl url;
        try { url = okhttp3.HttpUrl.get(profile.address); } catch (Exception invalid) { return null; }
        String path = url.encodedPath();
        if (!path.isEmpty() && !"/".equals(path)) return null;
        return url.newBuilder().encodedPath("/dav/").build().toString();
    }

    private static NetworkProfile copyOf(NetworkProfile source) {
        NetworkProfile copy = new NetworkProfile();
        copy.name = source.name;
        copy.protocol = source.protocol;
        copy.address = source.address;
        copy.username = source.username;
        copy.password = source.password;
        copy.authentication = source.authentication;
        copy.privateKey = source.privateKey;
        copy.privateKeyPassphrase = source.privateKeyPassphrase;
        copy.privateKeyName = source.privateKeyName;
        copy.domain = source.domain;
        copy.hostKeyFingerprint = source.hostKeyFingerprint;
        copy.previousName = source.previousName;
        return copy;
    }

    /**
     * Stores a newly learned host key on the already-saved profile with the same identity,
     * leaving the stored name, password and sidebar pin untouched.
     */
    private boolean persistFingerprint(NetworkProfile profile) throws Exception {
        return new NetworkProfileStore(activity).pinHostKey(profile);
    }

    /**
     * Copies a newly learned SFTP host key onto the profile and returns it, or null when
     * nothing was learned. Only a first-use connection reports a new key.
     */
    private static String adoptHostKey(NetworkProfile profile, RemoteClient client) {
        if (!(client instanceof SftpClient)) return null;
        SftpClient sftp = (SftpClient) client;
        if (!sftp.learnedHostKey()) return null;
        String learned = sftp.hostKeyFingerprint();
        if (learned == null || learned.isEmpty()) return null;
        profile.hostKeyFingerprint = learned;
        return learned;
    }

    /** Shows the pinned key once, so the user can compare it with the server's records. */
    private void showLearnedHostKey(String fingerprint) {
        if (fingerprint == null || fingerprint.isEmpty()) return;
        activity.handler.post(() -> {
            if (!closed && !activity.isDestroyed())
                feedback(
                        activity.getString(R.string.network_sftp_key_pinned, fingerprint));
        });
    }

    /** Compatibility entry point for the SMB-only case; any protocol now reconnects. */
    public RemoteFile reconnectClosedSmbShare(RemoteFile stale) throws IOException {
        if (!(stale.connection.client instanceof SmbClient))
            throw new IOException("This connection cannot be restored");
        return reconnect(stale);
    }

    /**
     * Opens a fresh session for a saved profile after the old socket died
     * (WebDAV keep-alive expiry, SFTP timeout, closed SMB share) and swaps it in
     * for the stale client, so the pane keeps its path and history.
     */
    public RemoteFile reconnect(RemoteFile stale) throws IOException {
        NetworkProfile profile = stale.connection.profile;
        if (closed || profile == null)
            throw new IOException("This connection has no saved account to restore; open it again from the sidebar");

        RemoteClient client = profile.connect();
        try {
            RemoteEntry root = client.stat("");
            if (root == null || !root.directory) throw new IOException("Connection root is not a folder");
            checkpoint();
            synchronized (clients) {
                if (closed) throw new IOException("Connection closed");
                clients.add(client);
                clients.remove(stale.connection.client);
            }
            RemoteFile.Connection connection = new RemoteFile.Connection(client, stale.connection.address,
                    stale.connection.storageId, stale.connection.storageIdentity, profile);
            try {
                AppExecutors.io().execute(() -> {
                    try { stale.connection.client.close(); } catch (Exception ignored) {}
                });
            } catch (RuntimeException rejected) {
                try { stale.connection.client.close(); } catch (Exception ignored) {}
            }
            return new RemoteFile(connection, stale.entry);
        } catch (Exception e) {
            synchronized (clients) { clients.remove(client); }
            client.close();
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("Could not reconnect", e);
        }
    }

    /** A remote listing together with the live folder, so a reconnect can replace the stale session. */
    public static final class Listing {
        public final RemoteFile folder;
        public final List<RemoteEntry> entries;

        Listing(RemoteFile folder, List<RemoteEntry> entries) {
            this.folder = folder;
            this.entries = entries;
        }
    }

    /** Lists a folder, reopening the session once when the socket has gone stale. */
    public Listing listRemote(RemoteFile folder) throws Exception {
        try {
            return new Listing(folder, folder.connection.client.list(folder.entry.path));
        } catch (Exception first) {
            if (!isRetriableRemoteFailure(first)) throw first;
            RemoteFile fresh = reconnect(folder);
            return new Listing(fresh, fresh.connection.client.list(fresh.entry.path));
        }
    }

    /** True for transport failures that a fresh session can plausibly fix. */
    public static boolean isRetriableRemoteFailure(Throwable error) {
        if (Thread.currentThread().isInterrupted()) return false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedIOException) return false;
            String message = cause.getMessage();
            if (message == null) continue;
            String lower = message.toLowerCase(java.util.Locale.ROOT);
            if (message.startsWith("WebDAV HTTP") || message.contains("Invalid WebDAV")
                    || message.contains("rejected the credentials")
                    || message.contains("already exists") || message.contains("Already exists")
                    || message.contains("Transfer cancelled") || message.contains("not a folder")
                    || message.contains("Not a WebDAV") || message.contains("may not read")
                    || lower.contains("auth fail") || lower.contains("status_logon_failure")
                    || lower.contains("401")
                    || lower.contains("host key")
                    || lower.contains("denied") || lower.contains("status_access_denied")
                    || lower.contains("403")
                    || lower.contains("no such file") || lower.contains("404"))
                return false;
        }
        return error instanceof IOException;
    }

    public static boolean isClosedSmbShareFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && message.contains("DiskShare has already been closed")) return true;
        }
        return false;
    }

    public RemoteSpace spaceForProfile(NetworkProfile profile) {
        RemoteSpace.Report report = spaceReports.get(profile.pinId());
        return report != null && report.identity().equals(profile.storageIdentity()) ? report.space() : null;
    }
    public boolean hasCheckedSpace(NetworkProfile profile) {
        RemoteSpace.Report report = spaceReports.get(profile.pinId());
        return report != null && report.identity().equals(profile.storageIdentity());
    }

    /** Refresh only live sessions, off-main and at most once a minute per connection. */
    public void refreshSpace(RemoteFile.Connection connection) {
        if (closed || connection.storageId == null) return;
        long now = SystemClock.elapsedRealtime();
        Long previous = spaceCheckTimes.putIfAbsent(connection.id, now);
        if (previous != null && (now - previous < 60_000 || !spaceCheckTimes.replace(connection.id, previous, now))) return;
        if (closed || workers.isShutdown()) return;
        try {
            workers.execute(() -> {
                try {
                    RemoteSpace space = connection.client.space();
                    if (closed) return;
                    spaceReports.put(connection.storageId, new RemoteSpace.Report(connection.storageIdentity, space));
                    activity.handler.post(() -> {
                        if (!closed && !activity.isDestroyed()) activity.refreshSidebarAsync(activity.getSidebarSectionOrder());
                    });
                } catch (Exception ignored) { /* Optional information must never break browsing. */ }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    @FunctionalInterface public interface Operation { void run() throws Exception; }

    public void runOperation(String title, Operation operation, Runnable onSuccess) {
        if (closed || workers.isShutdown()) return;
        final ProgressManager pm = new ProgressManager(activity, true)
                .setOperation(title)
                .setText(activity.getString(R.string.network_transfer_safety))
                .setCancellable(true)
                .setHideable(false)
                .show();
        try {
            Future<?> task = workers.submit(() -> {
                Exception failure = null;
                try { checkpoint(); operation.run(); checkpoint(); }
                catch (Exception e) { failure = e; }
                final Exception error = failure;
                final boolean cancelled = pm.isCancelling() || Thread.currentThread().isInterrupted();
                pm.onFinished();
                pm.dismiss();
                activity.handler.post(() -> {
                    if (closed || activity.isDestroyed()) return;
                    if (cancelled) return;
                    if (error != null) showError(error);
                    else if (onSuccess != null) onSuccess.run();
                });
            });
            pm.bindFuture(task);
        } catch (RejectedExecutionException ignored) {
            pm.dismiss();
        }
    }

    private void showError(Exception error) {
        activity.handler.post(() -> {
            if (!closed && !activity.isDestroyed()) new ErrorUtil(activity).showError(error);
        });
    }

    private static void checkpoint() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer cancelled");
    }

    public void create(RemoteFile folder, String name, boolean directory, boolean pane1) {
        runOperation(activity.getString(R.string.create), () -> {
            String path = RemotePath.child(folder.entry.path, name);
            if (folder.connection.client.stat(path) != null) throw new IOException("Destination already exists");
            if (directory) folder.connection.client.mkdir(path);
            else folder.connection.client.upload(path, new ByteArrayInputStream(new byte[0]), 0);
        }, () -> activity.loadFolderInPane(folder, pane1, false));
    }

    /** Called by the regular pane's existing copy/move worker, including SAF sources. */
    public void transferInto(List<Object> items, RemoteFile destination, boolean move,
                             FileUtils.TransferListener listener) throws IOException {
        try {
            for (Object item : items) {
                checkpoint();
                if (listener != null) listener.checkpoint();
                if (!(item instanceof File) || item instanceof FTPFileWrapper)
                    throw new IOException("Extract archive entries to a local folder before uploading");
                File source = (File) item;
                uploadSource(source, destination.connection.client, destination.entry.path, listener);
                checkpoint();
                if (listener != null) listener.checkpoint();
                if (move) deleteSource(source);
            }
        } finally { activity.handler.post(activity::refreshAllPanes); }
    }

    private void uploadSource(File source, RemoteClient destination, String parent,
                              FileUtils.TransferListener listener) throws IOException {
        checkpoint();
        if (listener != null) listener.checkpoint();
        if (!(source instanceof SafFile) && Files.isSymbolicLink(source.toPath()))
            throw new IOException("Symbolic links cannot be uploaded");
        String path = RemotePath.child(parent, source.getName());
        if (destination.stat(path) != null) throw new IOException("Destination already exists: " + source.getName());
        if (source.isDirectory()) {
            List<? extends File> children;
            if (source instanceof SafFile) children = SafFs.children((SafFile) source);
            else {
                File[] listed = source.listFiles();
                children = listed == null ? null : Arrays.asList(listed);
            }
            if (children == null) throw new IOException("Cannot read source folder: " + source.getName());
            destination.mkdir(path);
            for (File child : children) uploadSource(child, destination, path, listener);
        } else {
            if (listener != null) listener.onFile(source, new File("/network/" + path));
            try (InputStream input = PrivilegeManager.Staging.openInputStream(activity, source)) {
                InputStream monitored = new FilterInputStream(input) {
                    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                        if (listener != null) listener.checkpoint();
                        int count = super.read(buffer, offset, length);
                        if (count > 0 && listener != null) listener.onBytes(count);
                        return count;
                    }
                };
                // Provider metadata may not expose a reliable length: use chunked PUT.
                destination.upload(path, monitored, source instanceof SafFile ? -1 : source.length());
            }
        }
    }

    private void deleteSource(File source) throws IOException {
        if (source instanceof SafFile) {
            if (!SafFs.delete((SafFile) source)) throw new IOException("Uploaded, but could not delete source");
        } else if (!FileUtils.deleteTree(source, null)) throw new IOException("Uploaded, but could not delete source");
    }

    public void copyOut(RemoteFile source, boolean sourcePane1, boolean move) {
        File destination = sourcePane1 ? activity.pane2Folder : activity.pane1Folder;
        MainFilesArrayAdapter other = activity.paneFilesAdapter(!sourcePane1);
        RecyclerView opposite = activity.findViewById(sourcePane1 ? R.id.listViewPane2 : R.id.listViewPane1);
        boolean supported = opposite.getAdapter() instanceof MainFilesArrayAdapter
                || opposite.getAdapter() instanceof RemoteFilesArrayAdapter;
        runOperation(activity.getString(move ? R.string.move : android.R.string.copy), () -> {
            if (!supported || destination == null || destination instanceof FTPFileWrapper
                    || (other != null && other.isInZip))
                throw new IOException("Choose a destination folder, not an archive");
            if (destination instanceof RemoteFile remote && remote.connection.address.equals(source.connection.address)
                    && (remote.entry.path.equals(source.entry.path) || remote.entry.path.startsWith(source.entry.path + "/")))
                throw new IOException("Cannot copy a folder into itself");
            RemoteFile live = ensureRemote(source);
            if (destination instanceof RemoteFile) {
                RemoteFile remoteDestination = (RemoteFile) destination;
                File staging = makeStagingFolder();
                try {
                    File local = new File(staging, live.getName());
                    RemoteTransfers.download(live.connection.client, live.entry, local);
                    checkpoint();
                    RemoteTransfers.upload(ensureRemote(remoteDestination).connection.client,
                            remoteDestination.entry.path, local);
                } finally { FileUtils.deleteTree(staging, null); }
            } else if (destination instanceof SafFile) {
                File staging = makeStagingFolder();
                try {
                    File local = new File(staging, live.getName());
                    RemoteTransfers.download(live.connection.client, live.entry, local);
                    checkpoint();
                    List<SafFile> children = SafFs.children((SafFile) destination);
                    if (children == null) throw new IOException("Cannot read destination folder");
                    for (SafFile child : children) if (child.getName().equals(live.getName()))
                        throw new IOException("Destination already exists");
                    SafFs.copyFromRecursive(local, (SafFile) destination, null);
                } finally { FileUtils.deleteTree(staging, null); }
            } else {
                RemoteTransfers.download(live.connection.client, live.entry, new File(destination, live.getName()));
            }
            checkpoint();
            if (move) live.connection.client.delete(live.entry.path, live.isDirectory());
        }, activity::refreshAllPanes);
    }

    public boolean canCopyOut(RemoteFile source, boolean sourcePane1) {
        File destination = sourcePane1 ? activity.pane2Folder : activity.pane1Folder;
        MainFilesArrayAdapter other = activity.paneFilesAdapter(!sourcePane1);
        if (destination == null || destination instanceof FTPFileWrapper
                || (other != null && other.isInZip)) return false;
        if (destination instanceof RemoteFile remote) {
            return !remote.connection.address.equals(source.connection.address)
                    || (!remote.entry.path.equals(source.entry.path) && !remote.entry.path.startsWith(source.entry.path + "/"));
        }
        return other != null;
    }

    private File makeStagingFolder() throws IOException {
        File staging = new File(activity.getCacheDir(), "network_" + UUID.randomUUID());
        if (!staging.mkdir()) throw new IOException("Cannot create download cache");
        return staging;
    }

    /** A downloaded copy is intentionally local; edits require explicitly copying it back. */
    public void open(RemoteFile source, Consumer<File> opener) {
        File[] downloaded = {null};
        runOperation(activity.getString(R.string.network_downloading), () -> {
            RemoteFile live = ensureRemote(source);
            File staging = makeStagingFolder();
            try {
                downloaded[0] = new File(staging, live.getName());
                RemoteTransfers.download(live.connection.client, live.entry, downloaded[0]);
            } catch (Exception e) { FileUtils.deleteTree(staging, null); throw e; }
        }, () -> opener.accept(downloaded[0]));
    }

    public void close() {
        closed = true;
        pendingConnection = null;
        keyImportCallback = null;
        if (connections != null) connections.close();
        RemoteTransferQueue queue = activeTransferQueue;
        activeTransferQueue = null;
        if (queue != null) queue.cancelAndDismiss();
        workers.shutdownNow();
        File cacheDir = (activity != null && activity.getBaseContext() != null)
                ? activity.getCacheDir() : null;
        // Socket/logoff teardown must not block Android's UI thread.
        AppExecutors.io().execute(() -> {
            synchronized (clients) {
                for (RemoteClient client : clients) try { client.close(); } catch (Exception ignored) {}
                clients.clear();
            }
            deleteStaleStagingFoldersSync(cacheDir);
        });
    }
}
