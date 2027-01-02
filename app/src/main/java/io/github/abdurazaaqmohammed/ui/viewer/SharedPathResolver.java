package io.github.abdurazaaqmohammed.ui.viewer;

import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.privilege.api.ShellSession;
import io.github.abdurazaaqmohammed.privilege.internal.AccessManager;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;
import io.github.abdurazaaqmohammed.util.text.PackageGuards;
import io.github.abdurazaaqmohammed.util.text.ShellQuote;


import android.content.ContentUris;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.Os;
import android.util.Log;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;


/**
 * Fast replacement for the old LocateActivity path search.
 *
 * <p>Order is cheapest-first and every step is an indexed provider query or a
 * direct file check. The unbounded recursive disk walk that made "Locate" slow
 * is now a last resort: time-boxed, bounded, and cancellable. The single most
 * important speedup is using {@code RELATIVE_PATH + DISPLAY_NAME} from
 * MediaStore (API 29+) to reconstruct the path instead of walking the disk.
 */
public final class SharedPathResolver {

    /**
     * Hard stop for the last-resort disk walk so a huge tree can't hang the UI.
     * This budget is shared by every expensive step (package data dirs + walk)
     * so a no-hit resolution can't stack several full budgets.
     */
    private static final long DISK_WALK_BUDGET_MS = 8000L;
    private static final int DISK_WALK_MAX_DIRS = 4000;
    private static final int DISK_WALK_MAX_DEPTH = 6;

    /** Elevated walks shell out per directory, so keep this budget much tighter. */
    private static final int ELEVATED_MAX_DIRS = 600;
    private static final int ELEVATED_MAX_DEPTH = 8;

    private static final String[] LIKELY_DIRS = {
            "Download",
            "Download/WeiXin",
            "Download/QQ",
            "Download/Telegram",
            "Tencent/MicroMsg/Download",
            "Tencent/QQfile_recv",
            "Documents",
            "Pictures",
            "DCIM",
            "Movies",
            "Music",
            "Android/media",
            "WhatsApp",
            "Telegram",
    };

    private static final String[] IM_ELEVATED_REL_DIRS = {
            "Android/data/com.tencent.mm/MicroMsg/Download",
            "Android/data/com.tencent.mm/MicroMsg",
            "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv",
            "Android/data/com.tencent.tim/Tencent/TIMfile_recv",
            "Android/data/org.telegram.messenger/files",
            "Android/data/org.telegram.messenger.web/files",
            "Android/data/tw.nekomimi.nekogram/files",
            "Android/data/xyz.nextalone.nagram/files",
            "Android/data/com.radolyn.ayugram/files",
    };

    /** Cancellation hook so the activity can stop the walk in onDestroy. */
    public interface Cancel {
        boolean isCancelled();
    }

    public static final class Result {
        public String path;
        /** True when the path exists but only through root/shizuku. */
        public boolean needsElevated;
        /** True when the path is under a protected tree and no backend can read it. */
        public boolean inaccessible;
        /**
         * True when the path is only a same-name guess (name search without a
         * size confirmation). The UI must label these "Potential match" instead
         * of presenting them as the definite file.
         */
        public boolean potential;
        /**
         * True when the content was shared from another Android user/profile
         * (e.g. the work profile). Its file lives in that profile's storage,
         * which this process cannot see, so no lookup is attempted.
         */
        public boolean otherProfile;
        public String displayName;
        public long size = -1;
    }

    /** A name-search hit plus whether the size confirmed it. */
    static final class Hit {
        final String path;
        final boolean sizeMatched;

        Hit(String path, boolean sizeMatched) {
            this.path = path;
            this.sizeMatched = sizeMatched;
        }
    }

    private SharedPathResolver() {
    }

    public static Result resolve(Context ctx, Uri uri, Cancel cancel) {
        return resolve(ctx, uri, null, cancel);
    }

    /**
     * @param sourcePackage package of the app that shared the content, if known
     *                      (lets us search its private data dir first instead of
     *                      guessing by file name across all of storage).
     */
    public static Result resolve(Context ctx, Uri uri, String sourcePackage, Cancel cancel) {
        return resolve(ctx, uri, sourcePackage, null, -1L, cancel);
    }

    /**
     * Overload that accepts pre-queried display name and size to avoid a
     * redundant {@code ContentResolver.query} on the same URI.
     */
    public static Result resolve(Context ctx, Uri uri, String sourcePackage,
                                 String knownName, long knownSize, Cancel cancel) {
        Result r = new Result();
        if (ctx == null || uri == null) return r;
        // One shared budget for every expensive step (package data dirs + disk
        // walk). Previously each step got its own full budget, so a miss could
        // burn two to three budgets before returning.
        long deadline = System.currentTimeMillis() + DISK_WALK_BUDGET_MS;
        log("resolve start: " + uri + " sourcePackage=" + sourcePackage);
        if (knownName != null && !knownName.isEmpty()) {
            r.displayName = knownName;
            if (knownSize > 0) r.size = knownSize;
        } else {
            try {
                fillMeta(ctx, uri, r);
            } catch (Exception ignored) {
            }
        }
        log("meta: name=" + r.displayName + " size=" + r.size);

        // 0. Cross-profile share (work profile -> personal or back). The system
        // forwards such Uris as content://<userId>@<authority>/..., and the file
        // sits in the other profile's storage (/storage/emulated/<userId>, its
        // /data/user/<userId>), which no step below can reach. Searching anyway
        // only burns the whole budget and, worse, can "find" an unrelated file
        // with the same name in this profile. Stop right away.
        if (isFromOtherUser(uri)) {
            log("step0 uri belongs to another user/profile, skipping lookup");
            r.otherProfile = true;
            return r;
        }

        // 1. file:// — direct, no query at all. The exact path is known.
        try {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                String p = uri.getPath();
                log("step1 file:// path=" + p);
                if (p != null && !p.isEmpty()) {
                    if (accept(ctx, p, r) || (r.inaccessible && r.path != null)) {
                        r.potential = false;
                        return r;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 1b. /proc/self/fd/<fd> — instant kernel-level resolution for content:// URIs
        // backed by a real on-disk file (same technique used by MT Manager).
        try {
            String p = resolveViaProcFd(ctx, uri);
            log("step1b /proc/self/fd -> " + p);
            if (p != null && acceptProcFdPath(ctx, p, r)) {
                r.potential = false;
                return r;
            }
        } catch (Exception ignored) {
        }

        // 2. Document Uris — decoded, not searched.
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri)) {
                String p = resolveDocument(ctx, uri, r);
                log("step2 document uri -> " + p);
                if (p != null) {
                    if (accept(ctx, p, r) || (r.inaccessible && r.path != null)) {
                        r.potential = false;
                        return r;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 2b. FileProvider Uris. The manifest of the sharing app is the source
        // of truth: it declares which uri path prefix maps to which filesystem
        // root, so arbitrary (also custom) names like /share/... resolve to
        // e.g. /data/data/<pkg>/files instead of falling through to guessing.
        try {
            List<String> candidates = resolveFileProviderFromManifest(ctx, uri, sourcePackage);
            for (String p : candidates) {
                if (accept(ctx, p, r) || (r.inaccessible && r.path != null)) {
                    r.potential = false;
                    return r;
                }
            }
        } catch (Exception ignored) {
        }

        // 2c. Standard Android FileProvider tag heuristics & embedded paths.
        try {
            List<String> candidates = resolveFileProvider(ctx, uri, sourcePackage);
            log("step2c heuristic FileProvider -> " + candidates);
            for (String p : candidates) {
                if (accept(ctx, p, r) || (r.inaccessible && r.path != null)) {
                    r.potential = false;
                    return r;
                }
            }
        } catch (Exception ignored) {
        }

        // 3. Deprecated _data column — one indexed query, still instant where present.
        try {
            String p = queryDataColumn(ctx, uri);
            log("step3 _data column -> " + p);
            if (p != null && accept(ctx, p, r)) {
                r.potential = false;
                return r;
            }
        } catch (Exception ignored) {
        }

        // 4. MediaStore RELATIVE_PATH reconstruction — the fast path that replaces
        // the old disk walk for gallery/downloads shares on Android 10+.
        // This row belongs to the shared content itself, so it is confirmed.
        try {
            String p = resolveViaRelativePath(ctx, uri, r);
            if (p != null && accept(ctx, p, r)) {
                r.potential = false;
                return r;
            }
        } catch (Exception ignored) {
        }

        // 5. Indexed DISPLAY_NAME lookup across the MediaStore collections.
        // Confident only when the size confirms it is the same file; otherwise
        // the newest same-name row is kept as a potential match. This runs
        // BEFORE the expensive searches below: it is one indexed query, and a
        // hit here usually makes them unnecessary.
        Hit potential = null;
        try {
            if (r.displayName != null && !r.displayName.isEmpty()) {
                Hit hit = queryMediaStoreByName(ctx, r.displayName, r.size);
                if (hit != null && hit.sizeMatched && accept(ctx, hit.path, r)) {
                    r.potential = false;
                    return r;
                }
                if (hit != null) potential = hit;
            }
        } catch (Exception ignored) {
        }

        // 6. The sharing app's own data dirs, searched through the elevated
        // backend (prefer provider owner package over caller/referrer).
        String effectivePackage = null;
        try {
            String providerPkg = resolveProviderPackage(ctx, uri.getAuthority());
            if (PackageGuards.isPackageNameValid(providerPkg)) {
                effectivePackage = providerPkg;
            } else if (PackageGuards.isPackageNameValid(sourcePackage)) {
                effectivePackage = sourcePackage;
            }
        } catch (Exception ignored) {
            if (PackageGuards.isPackageNameValid(sourcePackage)) {
                effectivePackage = sourcePackage;
            }
        }
        try {
            if (PackageGuards.isPackageNameValid(effectivePackage) && !isCancelled(cancel)) {
                log("step6 searching data dirs of " + effectivePackage);
                Hit hit = searchPackageDataDirs(ctx, effectivePackage, nameForSearch(uri, r),
                        r.size, cancel, deadline);
                log("step6 data dir search -> " + (hit == null ? null : hit.path));
                if (hit != null && accept(ctx, hit.path, r)) {
                    r.potential = !hit.sizeMatched;
                    return r;
                }
            }
        } catch (Exception ignored) {
        }

        // 6b. Fast elevated probe for well-known IM protected download dirs
        // before falling back to a weak same-name MediaStore guess.
        try {
            String name = nameForSearch(uri, r);
            if (name != null && !name.isEmpty() && !isCancelled(cancel)
                    && PrivilegeManager.Files.fileOpsOn(ctx)) {
                File ext = Environment.getExternalStorageDirectory();
                if (ext != null) {
                    List<String> imDirs = new ArrayList<>(IM_ELEVATED_REL_DIRS.length);
                    for (String rel : IM_ELEVATED_REL_DIRS) {
                        imDirs.add(new File(ext, rel).getAbsolutePath());
                    }
                    Hit hit = searchViaElevatedFind(ctx, imDirs, name, r.size, cancel, deadline);
                    log("step6b IM elevated find -> " + (hit == null ? null : hit.path));
                    if (hit != null && accept(ctx, hit.path, r)) {
                        r.potential = !hit.sizeMatched;
                        return r;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (potential != null) {
            // A same-name candidate already exists; prefer the indexed candidate.
            if (accept(ctx, potential.path, r)) {
                r.potential = true;
                return r;
            }
        }

        // 7. Last resort: bounded walk of the likely dirs only. Same-name hits
        // here are guesses unless the size matches.
        try {
            String name = nameForSearch(uri, r);
            if (name != null && !name.isEmpty() && !isCancelled(cancel)) {
                Hit hit = boundedWalk(ctx, name, r.size, cancel, deadline);
                log("step7 bounded walk -> " + (hit == null ? null : hit.path));
                if (hit != null && accept(ctx, hit.path, r)) {
                    r.potential = !hit.sizeMatched;
                    return r;
                }
            }
        } catch (Exception ignored) {
        }
        log("resolve done: path=" + r.path + " inaccessible=" + r.inaccessible);
        return r;
    }

    /**
     * True for content Uris whose authority carries a user id other than ours
     * ("10@com.example.provider"). The framework adds that prefix when an
     * intent crosses users/profiles.
     */
    public static boolean isFromOtherUser(Uri uri) {
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) return false;
        String authority = uri.getEncodedAuthority();
        if (authority == null) return false;
        int at = authority.indexOf('@');
        if (at <= 0) return false;
        try {
            int userId = Integer.parseInt(authority.substring(0, at));
            int myUserId = android.os.Process.myUid() / 100000; // PER_USER_RANGE
            return userId >= 0 && userId != myUserId;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String nameForSearch(Uri uri, Result r) {
        if (r.displayName != null && !r.displayName.isEmpty()) return r.displayName;
        try {
            if (uri.getLastPathSegment() != null) {
                return new File(uri.getLastPathSegment()).getName();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ steps

    public static String stripUserFromAuthority(String authority) {
        if (authority == null || authority.isEmpty()) return authority;
        int at = authority.indexOf('@');
        if (at <= 0) return authority;
        for (int i = 0; i < at; i++) {
            char c = authority.charAt(i);
            if (c < '0' || c > '9') return authority;
        }
        return at + 1 < authority.length() ? authority.substring(at + 1) : "";
    }

    static boolean matchesAuthority(String declaredAuthorities, String target) {
        if (declaredAuthorities == null || declaredAuthorities.isEmpty()
                || target == null || target.isEmpty()) {
            return false;
        }
        if (target.equals(declaredAuthorities)) return true;
        int start = 0;
        int len = declaredAuthorities.length();
        while (start < len) {
            int semi = declaredAuthorities.indexOf(';', start);
            String part = semi < 0
                    ? declaredAuthorities.substring(start)
                    : declaredAuthorities.substring(start, semi);
            if (target.equals(part.trim())) return true;
            if (semi < 0) break;
            start = semi + 1;
        }
        return false;
    }

    static String toRootSearchPath(String path) {
        if (path == null || path.isEmpty()) return path;
        if (path.equals("/storage/emulated")) return "/data/media";
        if (path.startsWith("/storage/emulated/")) {
            return "/data/media/" + path.substring("/storage/emulated/".length());
        }
        return path;
    }

    private static String urlDecodeOnce(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static String extractEmbeddedPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) return null;
        String found = extractEmbeddedPathSingle(rawPath);
        if (found != null) return found;
        String decoded = urlDecodeOnce(rawPath);
        if (decoded != null && !decoded.equals(rawPath)) {
            return extractEmbeddedPathSingle(decoded);
        }
        return null;
    }

    private static String extractEmbeddedPathSingle(String path) {
        if (path == null || path.isEmpty()) return null;
        int idx = path.indexOf("/storage/emulated/");
        if (idx >= 0) return path.substring(idx);
        idx = path.indexOf("/sdcard/");
        if (idx >= 0) return "/storage/emulated/0/" + path.substring(idx + "/sdcard/".length());
        idx = path.indexOf("/data/media/");
        if (idx >= 0) return "/storage/emulated/" + path.substring(idx + "/data/media/".length());
        idx = path.indexOf("/data/user/");
        if (idx >= 0) return path.substring(idx);
        idx = path.indexOf("/data/data/");
        if (idx >= 0) return path.substring(idx);
        return null;
    }

    static String normalizeProcFdRawPath(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        if (!raw.startsWith("/")) return null;
        if (raw.endsWith(" (deleted)")) return null;
        if (raw.startsWith("/proc/") || raw.startsWith("/dev/") || raw.startsWith("/sys/")
                || raw.startsWith("/memfd:") || raw.startsWith("/anon_inode:")
                || raw.startsWith("pipe:") || raw.startsWith("socket:")) {
            return null;
        }
        String path = raw;
        if (path.startsWith("/data_mirror/data_ce/null/")) {
            return "/data/user/" + path.substring("/data_mirror/data_ce/null/".length());
        }
        if (path.startsWith("/data_mirror/data_de/null/")) {
            return "/data/user_de/" + path.substring("/data_mirror/data_de/null/".length());
        }
        if (path.startsWith("/data/media/")) {
            String rest = path.substring("/data/media/".length());
            int slash = rest.indexOf('/');
            if (slash > 0) {
                return "/storage/emulated/" + rest;
            }
            return path;
        }
        if (path.equals("/storage/self/primary")) {
            return "/storage/emulated/0";
        }
        if (path.startsWith("/storage/self/primary/")) {
            return "/storage/emulated/0/" + path.substring("/storage/self/primary/".length());
        }
        if (path.startsWith("/sdcard/")) {
            return "/storage/emulated/0/" + path.substring("/sdcard/".length());
        }
        String[] prefixes = {
                "/mnt/pass_through/",
                "/mnt/user/",
                "/mnt/installer/",
                "/mnt/androidwritable/"
        };
        for (String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                String rest = path.substring(prefix.length());
                int uidSlash = rest.indexOf('/');
                if (uidSlash > 0) {
                    String afterUid = rest.substring(uidSlash + 1);
                    if (afterUid.startsWith("emulated/")) {
                        return "/storage/" + afterUid;
                    }
                    if (afterUid.equals("self/primary")) {
                        return "/storage/emulated/0";
                    }
                    if (afterUid.startsWith("self/primary/")) {
                        return "/storage/emulated/0/" + afterUid.substring("self/primary/".length());
                    }
                    if (afterUid.equals("primary")) {
                        return "/storage/emulated/0";
                    }
                    if (afterUid.startsWith("primary/")) {
                        return "/storage/emulated/0/" + afterUid.substring("primary/".length());
                    }
                    if (!prefix.equals("/mnt/installer/") && !prefix.equals("/mnt/androidwritable/")) {
                        int volSlash = afterUid.indexOf('/');
                        if (volSlash > 0) {
                            String vol = afterUid.substring(0, volSlash);
                            if (!"emulated".equals(vol) && !"self".equals(vol)) {
                                return "/storage/" + afterUid;
                            }
                        }
                    }
                }
                break;
            }
        }
        if (path.startsWith("/mnt/media_rw/")) {
            String after = path.substring("/mnt/media_rw/".length());
            if (after.startsWith("emulated/")) {
                return "/storage/" + after;
            }
            int volSlash = after.indexOf('/');
            if (volSlash > 0) {
                String vol = after.substring(0, volSlash);
                if (!"emulated".equals(vol)) {
                    return "/storage/" + after;
                }
            }
        }
        return path;
    }

    private static String resolveDocument(Context ctx, Uri uri, Result r) {
        String doc;
        try {
            doc = DocumentsContract.getDocumentId(uri);
        } catch (Exception e) {
            return null;
        }
        if (doc == null) return null;
        String authority = stripUserFromAuthority(uri.getAuthority());

        if ("com.android.externalstorage.documents".equals(authority)) {
            int colon = doc.indexOf(':');
            String volume = colon < 0 ? "primary" : doc.substring(0, colon);
            String rel = colon < 0 ? "" : doc.substring(colon + 1);
            if ("home".equalsIgnoreCase(volume)) {
                File docs = new File(Environment.getExternalStorageDirectory(), "Documents");
                return (rel.isEmpty() ? docs : new File(docs, rel)).getAbsolutePath();
            }
            File base = "primary".equalsIgnoreCase(volume)
                    ? Environment.getExternalStorageDirectory()
                    : new File("/storage/" + volume);
            File f = rel.isEmpty() ? base : new File(base, rel);
            return f.getAbsolutePath();
        }
        if ("com.android.providers.downloads.documents".equals(authority)) {
            if (doc.startsWith("raw:")) return doc.substring(4);
            if (doc.startsWith("msf:") || doc.startsWith("msd:")) {
                boolean isFile = doc.startsWith("msf:");
                String idStr = doc.substring(4);
                try {
                    long id = Long.parseLong(idStr);
                    if (Build.VERSION.SDK_INT >= 29) {
                        Uri[] collections = isFile
                                ? new Uri[]{
                                        MediaStore.Files.getContentUri("external"),
                                        MediaStore.Downloads.EXTERNAL_CONTENT_URI}
                                : new Uri[]{
                                        MediaStore.Files.getContentUri("external")};
                        for (Uri col : collections) {
                            Uri content = ContentUris.withAppendedId(col, id);
                            String p = queryDataColumn(ctx, content);
                            if (p != null) return p;
                            p = resolveViaRelativePath(ctx, content, r);
                            if (p != null) return p;
                            p = queryPathById(ctx, col, id, r);
                            if (p != null) return p;
                        }
                    }
                } catch (NumberFormatException ignored) {
                }
                return null;
            }
            try {
                long id = Long.parseLong(doc);
                String[] downloadBases = {
                        "content://downloads/public_downloads",
                        "content://downloads/my_downloads",
                        "content://downloads/all_downloads"
                };
                for (String base : downloadBases) {
                    Uri content = ContentUris.withAppendedId(Uri.parse(base), id);
                    String p = queryDataColumn(ctx, content);
                    if (p != null) return p;
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    Uri[] collections = {
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            MediaStore.Files.getContentUri("external")
                    };
                    for (Uri col : collections) {
                        Uri content = ContentUris.withAppendedId(col, id);
                        String p = queryDataColumn(ctx, content);
                        if (p != null) return p;
                        p = resolveViaRelativePath(ctx, content, r);
                        if (p != null) return p;
                        p = queryPathById(ctx, col, id, r);
                        if (p != null) return p;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
            return null;
        }
        if ("com.android.providers.media.documents".equals(authority)) {
            int colon = doc.indexOf(':');
            if (colon > 0) {
                String type = doc.substring(0, colon);
                String id = doc.substring(colon + 1);
                try {
                    long numId = Long.parseLong(id);
                    List<Uri> collections = new ArrayList<>(2);
                    Uri primary = mediaCollectionFor(type);
                    if (primary != null) collections.add(primary);
                    if (Build.VERSION.SDK_INT >= 29
                            && ("document".equals(type) || "download".equals(type) || "file".equals(type))) {
                        Uri files = MediaStore.Files.getContentUri("external");
                        if (!collections.contains(files)) collections.add(files);
                    }
                    for (Uri collection : collections) {
                        Uri content = ContentUris.withAppendedId(collection, numId);
                        String p = queryDataColumn(ctx, content);
                        if (p != null) return p;
                        // _data is null on Android 10+; reuse the relative-path step.
                        p = resolveViaRelativePath(ctx, content, r);
                        if (p != null) return p;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    private static String queryPathById(Context ctx, Uri collection, long id, Result r) {
        if (Build.VERSION.SDK_INT < 29) return null;
        String[] projection = {
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
        };
        try (Cursor c = ctx.getContentResolver().query(
                collection, projection, MediaStore.MediaColumns._ID + "=?",
                new String[]{String.valueOf(id)}, null)) {
            if (c == null || !c.moveToFirst()) return null;
            int dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
            if (dataIdx >= 0) {
                String p = c.getString(dataIdx);
                if (p != null && !p.isEmpty()) return p;
            }
            int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            String name = nameIdx >= 0 ? c.getString(nameIdx) : r.displayName;
            String rel = relIdx >= 0 ? c.getString(relIdx) : null;
            if (name == null || name.isEmpty()) return null;
            File ext = Environment.getExternalStorageDirectory();
            if (ext == null) return null;
            File candidate = (rel == null || rel.isEmpty())
                    ? new File(ext, name) : new File(new File(ext, rel), name);
            return candidate.getAbsolutePath();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Uri mediaCollectionFor(String type) {
        if ("image".equals(type)) return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        if ("video".equals(type)) return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        if ("audio".equals(type)) return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        if (Build.VERSION.SDK_INT >= 29
                && ("document".equals(type) || "download".equals(type) || "file".equals(type))) {
            return MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        }
        if (Build.VERSION.SDK_INT >= 29) return MediaStore.Files.getContentUri("external");
        return null;
    }

    private static List<String> resolveFileProvider(Context ctx, Uri uri, String sourcePackage) {
        List<String> out = new ArrayList<>();
        if (uri == null) return out;
        String path = uri.getPath();
        if (path != null && !path.isEmpty()) {
            String embedded = extractEmbeddedPath(path);
            if (embedded != null) addUnique(out, embedded);
        }
        // Check common query params that carry raw file paths.
        String[] queryKeys = {"path", "file", "filepath", "filePath", "uri"};
        for (String key : queryKeys) {
            try {
                String val = uri.getQueryParameter(key);
                if (val == null || val.isEmpty()) continue;
                String embedded = extractEmbeddedPath(val);
                if (embedded != null) addUnique(out, embedded);
            } catch (Exception ignored) {
            }
        }
        if (path == null || path.isEmpty()) return out;

        String cleanAuth = stripUserFromAuthority(uri.getAuthority());
        String pkg = resolveProviderPackage(ctx, cleanAuth);
        if (pkg == null || pkg.isEmpty()) pkg = sourcePackage;
        if (pkg == null || pkg.isEmpty()) pkg = packageFromAuthority(cleanAuth);

        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        int slash = trimmed.indexOf('/');
        if (slash < 0) return out;
        String rootTag = trimmed.substring(0, slash);
        String relPath = trimmed.substring(slash + 1);
        if (relPath.isEmpty()) return out;

        File ext = Environment.getExternalStorageDirectory();
        if (pkg != null && !pkg.isEmpty()) {
            String tagLower = rootTag.toLowerCase(Locale.ROOT);
            File baseDir = null;
            if ("files".equals(tagLower) || "files_path".equals(tagLower) || "my_files".equals(tagLower)) {
                baseDir = new File("/data/user/0/" + pkg + "/files");
                addUnique(out, new File("/data/user_de/0/" + pkg + "/files", relPath).getAbsolutePath());
            } else if ("cache".equals(tagLower) || "cache_path".equals(tagLower) || "my_cache".equals(tagLower)) {
                baseDir = new File("/data/user/0/" + pkg + "/cache");
                addUnique(out, new File("/data/user_de/0/" + pkg + "/cache", relPath).getAbsolutePath());
            } else if ("external_files".equals(tagLower) || "external-files".equals(tagLower)
                    || "external-files-path".equals(tagLower) || "external_files_path".equals(tagLower)
                    || "my_external_files".equals(tagLower) || "beta_external_files_path".equals(tagLower)) {
                if (ext != null) baseDir = new File(ext, "Android/data/" + pkg + "/files");
            } else if ("external_cache".equals(tagLower) || "external-cache".equals(tagLower)
                    || "external-cache-path".equals(tagLower) || "external_cache_path".equals(tagLower)) {
                if (ext != null) baseDir = new File(ext, "Android/data/" + pkg + "/cache");
            } else if ("external_media".equals(tagLower) || "external-media".equals(tagLower)
                    || "external-media-path".equals(tagLower) || "external_media_path".equals(tagLower)) {
                if (ext != null) baseDir = new File(ext, "Android/media/" + pkg);
            } else if ("external".equals(tagLower) || "external-path".equals(tagLower) || "external_path".equals(tagLower)
                    || "external_storage".equals(tagLower) || "external_storage_root".equals(tagLower)
                    || "external-storage".equals(tagLower) || "external-storage-path".equals(tagLower)
                    || "sdcard".equals(tagLower) || "sdcard_root".equals(tagLower)
                    || "beta_external_path".equals(tagLower)) {
                baseDir = ext;
            } else if ("storage".equals(tagLower) && relPath.startsWith("emulated/")) {
                baseDir = new File("/storage");
            } else if ("root".equals(tagLower) || "root-path".equals(tagLower) || "root_path".equals(tagLower)
                    || "root_files".equals(tagLower) || "all_files".equals(tagLower)
                    || "device_root".equals(tagLower)) {
                baseDir = new File("/");
            }
            if (baseDir != null) {
                addUnique(out, new File(baseDir, relPath).getAbsolutePath());
            }
        }
        if (ext != null) {
            String[] knownExtPrefixes = {
                    "Android/data/", "Android/media/", "Download/", "DCIM/", "Pictures/",
                    "Documents/", "Movies/", "Music/", "Tencent/", "MicroMsg/",
                    "Telegram/", "WhatsApp/"
            };
            for (String pfx : knownExtPrefixes) {
                if (relPath.startsWith(pfx)) {
                    addUnique(out, new File(ext, relPath).getAbsolutePath());
                    break;
                }
            }
        }
        return out;
    }

    private static void addUnique(List<String> list, String value) {
        if (value == null || value.isEmpty() || list.contains(value)) return;
        list.add(value);
    }

    private static String resolveProviderPackage(Context ctx, String authority) {
        String cleanAuth = stripUserFromAuthority(authority);
        if (cleanAuth == null || cleanAuth.isEmpty()) return null;
        if (cleanAuth.startsWith("com.android.") || cleanAuth.startsWith("android.")
                || cleanAuth.startsWith("com.google.android.providers.")) {
            return null;
        }
        if (ctx != null) {
            try {
                ProviderInfo pi = ctx.getPackageManager().resolveContentProvider(cleanAuth, 0);
                if (pi != null && pi.packageName != null && !pi.packageName.isEmpty()) {
                    if (!pi.packageName.equals(ctx.getPackageName())) {
                        return pi.packageName;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return packageFromAuthority(cleanAuth);
    }

    /**
     * Resolves a {@code content://<authority>/<name>/<rel>} FileProvider uri by
     * reading the sharing app's own {@code FILE_PROVIDER_PATHS} meta-data, the
     * same xml the provider itself uses.
     */
    private static List<String> resolveFileProviderFromManifest(Context ctx, Uri uri, String sourcePackage) {
        List<String> candidates = new ArrayList<>();
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) return candidates;
        String auth = stripUserFromAuthority(uri.getAuthority());
        if (auth == null || auth.isEmpty()) return candidates;
        String pkg = sourcePackage;
        ProviderInfo provider = null;
        try {
            PackageManager pm = ctx.getPackageManager();
            try {
                provider = pm.resolveContentProvider(auth, PackageManager.GET_META_DATA);
            } catch (Exception ignored) {
            }
            if (provider == null && pkg != null && !pkg.isEmpty()) {
                provider = findProviderForAuthority(pm, pkg, auth);
            }
            if (provider == null) {
                for (ProviderInfo pi : pm.queryContentProviders(null, 0,
                        PackageManager.GET_META_DATA)) {
                    if (pi != null && matchesAuthority(pi.authority, auth)) {
                        provider = pi;
                        break;
                    }
                }
            }
        } catch (Exception e) {
            log("manifest provider lookup failed: " + e);
            return candidates;
        }
        if (provider == null || provider.metaData == null) return candidates;

        int xmlId = 0;
        for (String key : FILE_PROVIDER_META_KEYS) {
            try {
                xmlId = provider.metaData.getInt(key, 0);
            } catch (Exception ignored) {
            }
            if (xmlId != 0) break;
        }
        if (xmlId == 0) {
            try {
                for (String key : provider.metaData.keySet()) {
                    if (key == null) continue;
                    if (key.endsWith("FILE_PROVIDER_PATHS") || key.endsWith("PROVIDER_PATHS")) {
                        int val = provider.metaData.getInt(key, 0);
                        if (val != 0) {
                            xmlId = val;
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (xmlId == 0) return candidates;

        String path = uri.getPath();
        if (path == null || path.isEmpty()) return candidates;
        if (path.startsWith("/")) path = path.substring(1);
        int slash = path.indexOf('/');
        if (slash <= 0) return candidates;

        try {
            Resources res = ctx.getPackageManager()
                    .getResourcesForApplication(provider.packageName);
            List<PathEntry> entries = parseProviderPaths(res.getXml(xmlId));
            for (PathEntry entry : entries) {
                String matchName = null;
                if (entry.name != null && !entry.name.isEmpty()
                        && path.startsWith(entry.name + "/")) {
                    matchName = entry.name;
                } else if (entry.tag != null && !entry.tag.isEmpty()
                        && path.startsWith(entry.tag + "/")) {
                    matchName = entry.tag;
                }
                if (matchName == null) continue;
                String rest = path.substring(matchName.length() + 1);
                String base = baseForTag(ctx, provider.packageName, entry);
                if (base == null) continue;
                StringBuilder rel = new StringBuilder();
                if (entry.path != null && !entry.path.isEmpty() && !".".equals(entry.path)) {
                    rel.append(entry.path);
                    if (rel.charAt(rel.length() - 1) != '/') rel.append('/');
                }
                if (!rest.isEmpty()) rel.append(rest);
                String candidate = new File(base, rel.toString()).getAbsolutePath();
                log("manifest provider hit: " + candidate);
                addUnique(candidates, candidate);
                if ("files-path".equals(entry.tag) || "cache-path".equals(entry.tag)) {
                    String sub = "files-path".equals(entry.tag) ? "files" : "cache";
                    File deBase = new File("/data/user_de/0/" + provider.packageName, sub);
                    if (entry.root != null && !entry.root.isEmpty()) {
                        deBase = new File(deBase, entry.root);
                    }
                    addUnique(candidates, new File(deBase, rel.toString()).getAbsolutePath());
                }
            }
            if (candidates.isEmpty()) {
                log("manifest provider parsed, but no entry matches uri path '" + path + "'");
            }
        } catch (Exception e) {
            log("manifest provider parse failed: " + e);
        }
        return candidates;
    }

    /** Keys apps use to declare their provider paths xml. */
    private static final String[] FILE_PROVIDER_META_KEYS = {
            "android.support.FILE_PROVIDER_PATHS",
            "androidx.core.content.FileProvider.FILE_PROVIDER_PATHS",
    };

    private static ProviderInfo findProviderForAuthority(
            PackageManager pm, String pkg, String authority) {
        try {
            PackageInfo pi = pm.getPackageInfo(pkg,
                    PackageManager.GET_PROVIDERS
                            | PackageManager.GET_META_DATA);
            if (pi != null && pi.providers != null) {
                for (ProviderInfo p : pi.providers) {
                    if (p != null && matchesAuthority(p.authority, authority)) return p;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** One parsed {@code <tag name=... root=... path=.../>} xml entry. */
    private static final class PathEntry {
        String tag;
        String name;
        String root;
        String path;
    }

    private static List<PathEntry> parseProviderPaths(XmlResourceParser parser)
            throws Exception {
        List<PathEntry> entries = new ArrayList<>();
        try {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    PathEntry entry = new PathEntry();
                    entry.tag = parser.getName();
                    for (int i = 0; i < parser.getAttributeCount(); i++) {
                        String attr = parser.getAttributeName(i);
                        String value = parser.getAttributeValue(i);
                        if ("name".equals(attr)) entry.name = value;
                        else if ("root".equals(attr)) entry.root = value;
                        else if ("path".equals(attr)) entry.path = value;
                    }
                    if (entry.name == null || entry.name.isEmpty()) entry.name = entry.tag;
                    entries.add(entry);
                }
                event = parser.next();
            }
        } finally {
            try {
                parser.close();
            } catch (Exception ignored) {
            }
        }
        return entries;
    }

    /** Filesystem root for a provider xml tag, mirroring androidx FileProvider. */
    private static String baseForTag(Context ctx, String pkg, PathEntry entry) {
        String root = entry.root == null ? "" : entry.root;
        File base;
        switch (entry.tag) {
            case "root-path":
                base = new File(root.isEmpty() ? "/" : root);
                break;
            case "files-path": {
                String dataDir = dataDirOf(ctx, pkg);
                if (dataDir == null) return null;
                base = new File(dataDir, "files");
                break;
            }
            case "cache-path": {
                String dataDir = dataDirOf(ctx, pkg);
                if (dataDir == null) return null;
                base = new File(dataDir, "cache");
                break;
            }
            case "external-path":
                base = Environment.getExternalStorageDirectory();
                break;
            case "external-files-path":
                base = new File(Environment.getExternalStorageDirectory(),
                        "Android/data/" + pkg + "/files");
                break;
            case "external-cache-path":
                base = new File(Environment.getExternalStorageDirectory(),
                        "Android/data/" + pkg + "/cache");
                break;
            case "external-media-path":
                base = new File(Environment.getExternalStorageDirectory(),
                        "Android/media/" + pkg);
                break;
            default:
                // Custom tags only make sense when they carry a root attribute.
                if (!root.startsWith("/")) return null;
                base = new File(root);
                break;
        }
        if (base == null) return null;
        return root.isEmpty() || "root-path".equals(entry.tag)
                ? base.getAbsolutePath()
                : new File(base, root).getAbsolutePath();
    }

    private static String dataDirOf(Context ctx, String pkg) {
        try {
            ApplicationInfo info = ctx.getPackageManager()
                    .getApplicationInfo(pkg, 0);
            if (info != null && info.dataDir != null && !info.dataDir.isEmpty()) return info.dataDir;
        } catch (Exception ignored) {
        }
        return "/data/user/0/" + pkg;
    }

    private static void log(String message) {
        Log.d("SharedPathResolver", message);
    }

    private static String packageFromAuthority(String authority) {
        if (authority == null || authority.isEmpty()) return null;
        if (authority.startsWith("com.android.") || authority.startsWith("android.")) return null;
        String candidate = authority;
        while (candidate != null && !candidate.isEmpty()) {
            if (PackageGuards.isPackageNameValid(candidate)) return candidate;
            int dot = candidate.lastIndexOf('.');
            if (dot <= 0) break;
            candidate = candidate.substring(0, dot);
        }
        return null;
    }

    private static String queryDataColumn(Context ctx, Uri uri) {
        String[] projection = {MediaStore.MediaColumns.DATA};
        try (Cursor c = ctx.getContentResolver().query(uri, projection, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
                if (idx >= 0) {
                    String p = c.getString(idx);
                    if (p != null && !p.isEmpty()) return p;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Rebuilds {@code /storage/emulated/0/<RELATIVE_PATH>/<DISPLAY_NAME>} from a
     * single MediaStore query. One indexed lookup instead of a filesystem walk.
     */
    private static String resolveViaRelativePath(Context ctx, Uri uri, Result r) {
        if (Build.VERSION.SDK_INT < 29) return null;
        String[] projection = {
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
        };
        try (Cursor c = ctx.getContentResolver().query(uri, projection, null, null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            int dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
            if (dataIdx >= 0) {
                String p = c.getString(dataIdx);
                if (p != null && !p.isEmpty()) return p;
            }
            int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            String name = nameIdx >= 0 ? c.getString(nameIdx) : r.displayName;
            String rel = relIdx >= 0 ? c.getString(relIdx) : null;
            if (name == null || name.isEmpty()) return null;
            File ext = Environment.getExternalStorageDirectory();
            if (ext == null) return null;
            File candidate = (rel == null || rel.isEmpty())
                    ? new File(ext, name) : new File(new File(ext, rel), name);
            return candidate.getAbsolutePath();
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Searches the sharing app's private data dirs through the elevated backend
     * — the same {@code listWithStat} call the file manager uses to browse
     * {@code /data/data}. Plain {@code File.listFiles()} always returns null
     * there for the app uid, which is why the old resolver never found these.
     */
    private static Hit searchPackageDataDirs(Context ctx, String pkg, String name,
                                             long size, Cancel cancel, long deadline) {
        if (name == null || name.isEmpty()) return null;
        boolean elevated;
        try {
            elevated = PrivilegeManager.Files.fileOpsOn(ctx);
        } catch (Exception e) {
            elevated = false;
        }
        AccessManager.Backend backend = AccessManager.fileBackend(ctx);
        List<String> extBases = new ArrayList<>(2);
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) {
                extBases.add(new File(ext, "Android/data/" + pkg).getAbsolutePath());
                extBases.add(new File(ext, "Android/media/" + pkg).getAbsolutePath());
            }
        } catch (Exception ignored) {
        }
        List<String> privateBases = new ArrayList<>(2);
        privateBases.add("/data/user/0/" + pkg);
        privateBases.add("/data/user_de/0/" + pkg);

        if (elevated && !isCancelled(cancel)) {
            // Stage A: external Android/data + Android/media first (fast, works on both Root & Shizuku).
            Hit extHit = searchViaElevatedFind(ctx, extBases, name, size, cancel, deadline);
            if (extHit != null) return extHit;
            // Stage B: private /data/user{,_de}/0/<pkg> (Root only; Shizuku uid 2000 cannot read it).
            if (backend == AccessManager.Backend.ROOT && !isCancelled(cancel)
                    && System.currentTimeMillis() < deadline) {
                Hit privHit = searchViaElevatedFind(ctx, privateBases, name, size, cancel, deadline);
                if (privHit != null) return privHit;
            }
        }

        List<String> walkBases = new ArrayList<>(extBases.size() + privateBases.size());
        walkBases.addAll(extBases);
        if (backend == AccessManager.Backend.ROOT) {
            walkBases.addAll(privateBases);
        }
        int[] visited = {0};
        for (String base : walkBases) {
            if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return null;
            boolean reachable;
            try {
                reachable = new File(base).isDirectory() || PrivilegeManager.Files.exists(ctx, base);
            } catch (Exception e) {
                reachable = false;
            }
            if (!reachable) continue;
            if (!elevated && base.startsWith("/data/")) continue;
            Hit hit = searchElevatedTree(ctx, base, name, size, cancel, deadline, visited);
            if (hit != null) return hit;
        }
        return null;
    }

    private static Hit searchViaElevatedFind(Context ctx, List<String> bases, String name,
                                             long size, Cancel cancel, long deadline) {
        if (bases == null || bases.isEmpty() || name == null || name.isEmpty() || isCancelled(cancel)) {
            return null;
        }
        long remainingMs = deadline - System.currentTimeMillis();
        if (remainingMs <= 0) return null;
        int timeoutSec = (int) Math.min(8, Math.max(2, (remainingMs + 999) / 1000));
        boolean isRoot = AccessManager.fileBackend(ctx) == AccessManager.Backend.ROOT;
        try {
            String escapedName = ShellQuote.escapeShellArg(escapeFindPattern(name));
            StringBuilder script = new StringBuilder("for b in");
            for (String base : bases) {
                if (base == null || base.isEmpty()) continue;
                String target = isRoot ? toRootSearchPath(base) : base;
                script.append(' ').append(ShellQuote.escapeShellArg(target));
            }
            script.append("; do [ -d \"$b\" ] || continue; find \"$b\" -maxdepth 8 -type f -name ")
                    .append(escapedName)
                    .append(" 2>/dev/null; done | head -n 30 | while IFS= read -r p; do ")
                    .append("[ -z \"$p\" ] && continue; ")
                    .append("s=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\" 2>/dev/null || echo -1); ")
                    .append("printf '%s::%s\\n' \"$s\" \"$p\"; ");
            if (size > 0) {
                script.append("[ \"$s\" = \"").append(size).append("\" ] && break; ");
            }
            script.append("done; true");
            ShellSession.ShellResult res = PrivilegeManager.Files.execute(ctx, script.toString(), timeoutSec);
            if (res == null || res.output() == null || res.output().isEmpty()) return null;
            StringBuilder normalized = new StringBuilder(res.output().length());
            for (String line : res.output().split("\n")) {
                int sep = line.indexOf("::");
                if (sep <= 0) continue;
                String rawSize = line.substring(0, sep).trim();
                String rawPath = line.substring(sep + 2).trim();
                if (rawPath.isEmpty()) continue;
                String normPath = normalizeProcFdRawPath(rawPath);
                if (normPath == null) normPath = rawPath;
                if (isOwnStagingDir(ctx, normPath)) continue;
                normalized.append(rawSize).append("::").append(normPath).append('\n');
            }
            return hitFromStatOutput(normalized.toString(), size);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String escapeFindPattern(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\\' || c == '*' || c == '?' || c == '[' || c == ']') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** Parses {@code stat -c %s::%n} lines into the best hit: size match first, else first name match. */
    static Hit hitFromStatOutput(String output, long size) {
        if (output == null) return null;
        Hit nameMatch = null;
        for (String line : output.split("\n")) {
            int sep = line.indexOf("::");
            if (sep <= 0) continue;
            String path = line.substring(sep + 2).trim();
            if (path.isEmpty()) continue;
            long len;
            try {
                len = Long.parseLong(line.substring(0, sep).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (size > 0 && len == size) return new Hit(path, true);
            if (nameMatch == null) nameMatch = new Hit(path, false);
        }
        return nameMatch;
    }

    private static String shellQuote(String s) {
        return ShellQuote.quoteForSh(s);
    }

    /**
     * Iterative bounded DFS using the elevated listing backend (root/shizuku),
     * falling back to plain listing for world-readable trees. Mirrors how the
     * file manager lists protected dirs instead of relying on the app uid.
     */
    private static Hit searchElevatedTree(Context ctx, String base, String name, long size,
                                          Cancel cancel, long deadline, int[] visited) {
        Deque<String> paths = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        paths.push(base);
        depths.push(0);
        Hit nameMatch = null;
        while (!paths.isEmpty()) {
            if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return nameMatch;
            if (visited[0]++ > ELEVATED_MAX_DIRS) return nameMatch;
            String dir = paths.pop();
            int depth = depths.pop();
            if (depth > ELEVATED_MAX_DEPTH) continue;
            if (isOwnStagingDir(ctx, dir)) continue;
            File[] entries = listDirAny(ctx, dir);
            if (entries == null) continue;
            for (File child : entries) {
                if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return nameMatch;
                String childName;
                boolean isDir;
                long len;
                try {
                    childName = child.getName();
                    isDir = child.isDirectory();
                    len = child.length();
                } catch (Exception ignored) {
                    continue;
                }
                if (isDir) {
                    if (depth < ELEVATED_MAX_DEPTH) {
                        paths.push(dir + "/" + childName);
                        depths.push(depth + 1);
                    }
                } else if (name.equals(childName)) {
                    if (size > 0 && len == size) return new Hit(dir + "/" + childName, true);
                    if (nameMatch == null) nameMatch = new Hit(dir + "/" + childName, false);
                }
            }
        }
        return nameMatch;
    }

    /** Plain listing first (free); elevated shell listing for protected trees. */
    private static File[] listDirAny(Context ctx, String dir) {
        try {
            File[] plain = new File(dir).listFiles();
            if (plain != null && plain.length > 0) return plain;
            File[] elevated = PrivilegeManager.Files.listWithStat(ctx, dir);
            if (elevated != null && elevated.length > 0) return elevated;
            return plain != null ? plain : elevated;
        } catch (Exception e) {
            try {
                return PrivilegeManager.Files.listWithStat(ctx, dir);
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private static Hit queryMediaStoreByName(Context ctx, String name, long size) {
        List<Uri> collections = new ArrayList<>(5);
        collections.add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        collections.add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
        collections.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI);
        if (Build.VERSION.SDK_INT >= 29) {
            collections.add(MediaStore.Downloads.EXTERNAL_CONTENT_URI);
            collections.add(MediaStore.Files.getContentUri("external"));
        }
        String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        String[] args = {name};
        String[] projection = Build.VERSION.SDK_INT >= 29
                ? new String[]{
                        MediaStore.MediaColumns.DATA,
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                }
                : new String[]{
                        MediaStore.MediaColumns.DATA,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                };
        boolean elevated = false;
        try {
            elevated = PrivilegeManager.Files.fileOpsOn(ctx);
        } catch (Exception ignored) {
        }
        File ext = Environment.getExternalStorageDirectory();
        Hit best = null;
        for (Uri collection : collections) {
            try (Cursor c = ctx.getContentResolver().query(
                    collection, projection, selection, args,
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (c == null) continue;
                int dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
                int relIdx = Build.VERSION.SDK_INT >= 29
                        ? c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) : -1;
                int sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
                while (c.moveToNext()) {
                    String p = dataIdx >= 0 ? c.getString(dataIdx) : null;
                    if ((p == null || p.isEmpty()) && relIdx >= 0 && ext != null) {
                        String rel = c.getString(relIdx);
                        if (rel != null && !rel.isEmpty()) {
                            p = new File(new File(ext, rel), name).getAbsolutePath();
                        }
                    }
                    if (p == null || p.isEmpty()) continue;
                    if (size > 0 && sizeIdx >= 0 && c.getLong(sizeIdx) == size) {
                        if (new File(p).exists()
                                || (elevated && PrivilegeManager.Files.elevatedExists(ctx, p))) {
                            return new Hit(p, true);
                        }
                        if (best == null) best = new Hit(p, false);
                    } else if (best == null) {
                        best = new Hit(p, false);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    private static Hit boundedWalk(Context ctx, String name, long size, Cancel cancel, long deadline) {
        int[] visited = {0};
        Hit nameMatch = null;
        for (String root : candidateRoots(ctx)) {
            if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return nameMatch;
            File rootFile = new File(root);
            if (!rootFile.isDirectory()) continue;
            Hit hit = searchDir(ctx, rootFile, name, size, 0, visited, deadline, cancel);
            if (hit != null) {
                if (hit.sizeMatched) return hit;
                if (nameMatch == null) nameMatch = hit;
            }
        }
        return nameMatch;
    }

    /**
     * Copies this app staged in its own cache dirs (previous shares, editor
     * scratch files). Locating the "original" there would hand back our own
     * leftover temp copy.
     */
    private static boolean isOwnStagingDir(Context ctx, String path) {
        try {
            File cache = ctx.getCacheDir();
            if (cache != null && path.startsWith(cache.getAbsolutePath())) return true;
            for (File dir : ctx.getExternalCacheDirs()) {
                if (dir != null && path.startsWith(dir.getAbsolutePath())) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static Hit searchDir(Context ctx, File dir, String name, long size, int depth,
                                 int[] visited, long deadline, Cancel cancel) {
        if (depth > DISK_WALK_MAX_DEPTH) return null;
        if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return null;
        if (visited[0]++ > DISK_WALK_MAX_DIRS) return null;
        if (isOwnStagingDir(ctx, dir.getAbsolutePath())) return null;
        File[] children;
        try {
            children = dir.listFiles();
        } catch (Exception e) {
            return null;
        }
        if (children == null) return null;
        Hit nameMatch = null;
        for (File child : children) {
            if (isCancelled(cancel) || System.currentTimeMillis() > deadline) return nameMatch;
            try {
                if (child.isDirectory()) {
                    Hit found = searchDir(ctx, child, name, size, depth + 1, visited, deadline, cancel);
                    if (found != null) {
                        if (found.sizeMatched) return found;
                        if (nameMatch == null) nameMatch = found;
                    }
                } else if (child.getName().equals(name)) {
                    if (size > 0 && child.length() == size) {
                        return new Hit(child.getAbsolutePath(), true);
                    }
                    // Among same-name guesses prefer the most recently modified
                    // file instead of whichever the walk stumbled on first.
                    if (nameMatch == null
                            || child.lastModified() > new File(nameMatch.path).lastModified()) {
                        nameMatch = new Hit(child.getAbsolutePath(), false);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return nameMatch;
    }

    private static List<String> candidateRoots(Context ctx) {
        Set<String> roots = new LinkedHashSet<>();
        try {
            File external = Environment.getExternalStorageDirectory();
            if (external != null) {
                for (String dir : LIKELY_DIRS) {
                    roots.add(new File(external, dir).getAbsolutePath());
                }
                roots.add(external.getAbsolutePath());
            }
        } catch (Exception ignored) {
        }
        try {
            for (File dir : ctx.getExternalFilesDirs(null)) {
                if (dir == null) continue;
                File storage = dir;
                for (int i = 0; i < 4 && storage != null; i++) storage = storage.getParentFile();
                if (storage != null && !storage.getAbsolutePath().startsWith("/storage/Android")) {
                    for (String rel : LIKELY_DIRS) {
                        roots.add(new File(storage, rel).getAbsolutePath());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(roots);
    }

    // ------------------------------------------------------------------ helpers

    private static void fillMeta(Context ctx, Uri uri, Result r) {
        String[] projection = {
                OpenableColumns.DISPLAY_NAME,
                OpenableColumns.SIZE,
        };
        try (Cursor c = ctx.getContentResolver().query(uri, projection, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0) r.displayName = c.getString(nameIdx);
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    long s = c.getLong(sizeIdx);
                    if (s > 0) r.size = s;
                }
            }
        } catch (Exception ignored) {
        }
        if (r.displayName == null || r.displayName.isEmpty()) {
            try {
                String last = uri.getLastPathSegment();
                if (last != null) r.displayName = new File(last).getName();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Records the path and classifies protected trees: anything the app uid
     * cannot actually read/open under /data or another app's Android/data|obb
     * is only locatable with an elevated backend — otherwise it is reported as
     * inaccessible instead of pretending a local FUSE check could read it.
     */
    private static boolean accept(Context ctx, String path, Result r) {
        if (path == null || path.isEmpty()) return false;
        boolean protectedPath = isProtected(ctx, path);
        try {
            File f = new File(path);
            if (isDirectlyAccessible(f)) {
                boolean parentBlocked = protectedPath && f.getParentFile() != null
                        && f.getParentFile().list() == null;
                if (!parentBlocked) {
                    r.path = path;
                    r.needsElevated = false;
                    r.inaccessible = false;
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        boolean elevated = false;
        try {
            elevated = PrivilegeManager.Files.fileOpsOn(ctx);
        } catch (Exception ignored) {
        }
        if (elevated) {
            try {
                if (PrivilegeManager.Files.elevatedExists(ctx, path)) {
                    r.path = path;
                    r.needsElevated = true;
                    r.inaccessible = false;
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        if (protectedPath && !elevated) {
            // Remember the path so the UI can explain *why* locate is off,
            // but don't treat it as resolved.
            if (r.path == null) r.path = path;
            r.needsElevated = true;
            r.inaccessible = true;
        }
        return false;
    }

    /**
     * Resolves a {@code content://} URI backed by a real file descriptor by
     * reading the kernel symlink at {@code /proc/self/fd/<fd>}. Returns null
     * for virtual pipes, memfds, deleted files, or our own staging directory.
     */
    private static String resolveViaProcFd(Context ctx, Uri uri) {
        if (ctx == null || uri == null || !"content".equalsIgnoreCase(uri.getScheme())) {
            return null;
        }
        ParcelFileDescriptor pfd = null;
        AssetFileDescriptor afd = null;
        try {
            try {
                pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
            } catch (Throwable ignored) {
            }
            if (pfd == null) {
                try {
                    afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r");
                    if (afd != null) {
                        pfd = afd.getParcelFileDescriptor();
                    }
                } catch (Throwable ignored) {
                }
            }
            if (pfd == null) return null;
            int fd = pfd.getFd();
            if (fd < 0) return null;
            String raw = null;
            try {
                raw = Os.readlink("/proc/self/fd/" + fd);
            } catch (Throwable ignored) {
            }
            if ((raw == null || raw.isEmpty()) && PrivilegeManager.Files.fileOpsOn(ctx)) {
                try {
                    String cmd = "readlink /proc/" + Process.myPid() + "/fd/" + fd;
                    ShellSession.ShellResult res = PrivilegeManager.Files.execute(ctx, cmd, 2);
                    if (res != null && res.isSuccess() && res.output() != null) {
                        raw = res.output().trim();
                    }
                } catch (Throwable ignored) {
                }
            }
            return normalizeProcFdPath(ctx, raw);
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                if (afd != null) afd.close();
                else if (pfd != null) pfd.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String normalizeProcFdPath(Context ctx, String raw) {
        String path = normalizeProcFdRawPath(raw);
        if (path == null || path.isEmpty()) return null;
        if (isOwnStagingDir(ctx, raw) || isOwnStagingDir(ctx, path)) return null;
        return path;
    }

    /**
     * Fast acceptance for a path obtained directly from an open kernel fd.
     * Since the fd already proves existence on disk, skips the extra elevated
     * {@code stat} shell round-trip when an elevated backend is active.
     */
    private static boolean acceptProcFdPath(Context ctx, String path, Result r) {
        if (path == null || path.isEmpty()) return false;
        boolean protectedPath = isProtected(ctx, path);
        try {
            File f = new File(path);
            if (isDirectlyAccessible(f)) {
                boolean parentBlocked = protectedPath && f.getParentFile() != null
                        && f.getParentFile().list() == null;
                if (!parentBlocked) {
                    r.path = path;
                    r.needsElevated = false;
                    r.inaccessible = false;
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        boolean elevated = false;
        try {
            elevated = PrivilegeManager.Files.fileOpsOn(ctx);
        } catch (Exception ignored) {
        }
        if (elevated) {
            r.path = path;
            r.needsElevated = true;
            r.inaccessible = false;
            return true;
        }
        if (protectedPath) {
            r.path = path;
            r.needsElevated = true;
            r.inaccessible = true;
            return true;
        }
        return accept(ctx, path, r);
    }

    private static boolean isDirectlyAccessible(File f) {
        if (f == null) return false;
        try {
            if (!f.exists()) return false;
            if (f.isDirectory()) {
                return f.list() != null;
            }
            if (f.isFile()) {
                try (InputStream in = new FileInputStream(f)) {
                    return true;
                }
            }
            return f.canRead();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isProtected(Context ctx, String path) {
        if (path == null || path.isEmpty()) return false;
        if (path.startsWith("/data/")
                || path.equals("/data")
                || path.startsWith("/data_mirror/")
                || path.equals("/data_mirror")
                || path.startsWith("/config/")
                || path.startsWith("/sys/")
                || path.startsWith("/proc/")) {
            return true;
        }
        String normalized = path;
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        return isProtectedScopedSegment(ctx, normalized, lower, "/android/data")
                || isProtectedScopedSegment(ctx, normalized, lower, "/android/obb");
    }

    private static boolean isProtectedScopedSegment(Context ctx, String path, String lower, String marker) {
        if (lower.endsWith(marker)) return true;
        int idx = lower.indexOf(marker + "/");
        if (idx < 0) return false;
        int pkgStart = idx + marker.length() + 1;
        int nextSlash = path.indexOf('/', pkgStart);
        String pkg = nextSlash >= 0 ? path.substring(pkgStart, nextSlash) : path.substring(pkgStart);
        if (pkg.isEmpty()) return true;
        String ownPkg = ctx != null ? ctx.getPackageName() : null;
        return ownPkg == null || ownPkg.isEmpty() || !ownPkg.equals(pkg);
    }

    private static boolean isCancelled(Cancel cancel) {
        try {
            return cancel != null && cancel.isCancelled();
        } catch (Exception e) {
            return true;
        }
    }
}
