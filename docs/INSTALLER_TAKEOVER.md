# Default APK handler (root, no Xposed) + InxLocker fallback

Hard rule: **no component is ever disabled or enabled** — not the platform
installer's `InstallStart`, not a third-party installer's activity. Every
earlier version of this feature broke that rule and left devices in states that
needed a watchdog to undo; both are gone.

What is left is the only mechanism Android actually offers: the resolver
preference (`PreferredActivity`) for the APK `VIEW` intent.

## Pieces

| Path | Role |
|---|---|
| `app/.../apk/DefaultInstallerManager.java` | Handler probe, preference clearing, the resolver intent. No `pm disable` / `pm enable` call exists in this file. |
| `app/.../apk/SystemPackageInstallerActivity.java` | Translucent relay: the candidate the resolver offers, and the thing "Always" remembers. |
| `app/.../apk/XposedFallbackInstaller.java` | Last resort: installs the bundled InxLocker module, hands the user to LSPosed. |
| `app/src/main/assets/inxlocker.apk` | Unmodified upstream InxLocker 1.6.75 (GPL-3.0); provenance in `inxlocker-NOTICE.txt`. |
| `app/src/main/res/layout/settings_page_root.xml` | The two cards: "default handler" and "Xposed fallback". |

## Mechanism

Android picks the APK handler in this order:

1. a `PreferredActivity` record for `VIEW` + `application/vnd.android.package-archive`;
2. otherwise, if two or more apps match, the framework resolver ("Just once" /
   "Always");
3. otherwise the single matching app — on stock installs, the platform
   installer's `InstallStart`.

Only step 1 persists, and only the framework's "Always" button (or a system-uid
caller holding `SET_PREFERRED_APPLICATIONS`) can write it. An app cannot write
it for itself, so the flow is: make sure no stale preference hides the resolver,
then let the user press "Always" once.

```
cmd package clear-package-preferred-activities com.android.packageinstaller
cmd package clear-package-preferred-activities <current third-party handler>
# then fire a real implicit VIEW for our own base.apk -> resolver -> Always
```

Clearing a preference is not disabling: the app keeps its enabled state, its
data and every other intent filter, and the platform installer keeps working
throughout, including from `PackageManagerService` (which lives in
`system_server`, not in the installer app).

`android:priority="1000"` on the relay's filter exists for ROMs that resolve by
priority instead of showing the resolver: with priority 0 the platform
installer is unbeatable there. Priority only changes ordering.

## Verification

```bash
# who gets APK intents on this device?
adb shell cmd package resolve-activity --brief \
  -a android.intent.action.VIEW -c android.intent.category.DEFAULT \
  -d 'content://x/y.apk' -t application/vnd.android.package-archive

# did "Always" stick? (the record the framework itself reads)
adb shell dumpsys package | sed -n '/Preferred Activities User/,/^$/p' | grep -A8 package-archive
```

In-app the same two facts are shown on the card: the resolved handler and, via
`PackageManager#getPreferredActivities`, whether MPlite actually owns the record.

## Rollback

"Clear default" runs `clear-package-preferred-activities <own package>`. The
platform installer becomes the handler again the moment the record is gone;
nothing else was ever changed, so there is no state to repair and no boot risk.

## InxLocker fallback

Some ROMs never reach step 2 — the framework routes installs itself and the
resolver is unreachable from user space. There, hooking is the only option, so
the module ships inside the APK and is installed on request:

```bash
cp <cache>/mplite_inxlocker.apk /data/local/tmp/mplite_inxlocker.apk
chmod 0644 /data/local/tmp/mplite_inxlocker.apk
pm install -r -d /data/local/tmp/mplite_inxlocker.apk   # -> Success
```

The staging copy lives in `/data/local/tmp` because an APK in this app's private
cache is not readable for the package manager under SELinux. Installation is
all the app does: activation and scope belong to LSPosed, so the card opens the
manager and lists the remaining steps instead of claiming success.

License: InxLocker is GPL-3.0 (upstream `github.com/Chimioo/InxLocker`), the
bundled binary is unmodified, and the notice is shipped as an asset. MPlite is
GPL-3.0 as well, so redistribution is compatible.

## History

Everything below describes the removed approaches. The Zygisk hook, the LSPosed
`system_server` hook, the `pm disable com.android.packageinstaller/.InstallStart`
takeover and its `mplite_watchdog` APatch module are all gone — the module
directory no longer exists. Kept because these pitfalls are expensive to
rediscover.

### Zygisk era — pieces

| Path | Role |
|---|---|
| `zygisk_installer_hook/jni/main.cpp` | Zygisk module: hooks `startActivity`-family transactions into `IActivityTaskManager` and rewrites the `Intent` in the parcel. |
| `zygisk_installer_hook/jni/zygisk.hpp` | Vendored Zygisk module API header (GPL-3.0-compatible, see NOTICE). |
| `zygisk_installer_hook/{module.prop,customize.sh,service.sh}` | Flashable module metadata and install/ service scripts. |
| `zygisk_installer_hook/zygisk/*.so` | Prebuilt `arm64-v8a` / `armeabi-v7a` module binaries (committed so a checkout builds the APK without an NDK). |
| `app/src/main/assets/mplite_installer_hook.zip` | The module zip the app ships and installs through `ksud`/`apd`/`magisk`. |
| `app/.../apk/DefaultInstallerManager.java` | root shell plumbing: status query, enable flag, module install. |
| `app/.../apk/SystemPackageInstallerActivity.java` | Translucent relay that stages the incoming APK URI and forwards it into the app. |
| `tools/build-zygisk-installer-hook.sh` | Rebuilds both `.so` files and repacks the asset zip. |

## State files (device)

| Path | Written by | Meaning |
|---|---|---|
| `/data/adb/mplite_takeover_enabled` | app (`setTakeoverEnabled`) / `customize.sh` | Hook active. Toggling needs no reboot. |
| `/data/adb/mplite_target_pkg` | app | Package name the hook should target; absent → `com.system.power`. |
| `/data/adb/modules/mplite_installer_hook/` | module manager | Module payload; presence of `update` means "reboot required". |

`mplite_target_pkg` exists so a renamed or suffixed build (for example a
`.editorregression` variant) still resolves to itself. The hook trims it, accepts
only `[A-Za-z0-9_.]`, and falls back to the default on anything else — a
corrupted file can never become a bogus `ComponentName`.

## Behaviour rules

- Intercepted actions: `VIEW` and `INSTALL_PACKAGE` only.
- `android.content.pm.action.CONFIRM_INSTALL` is deliberately **not** intercepted:
  session-confirmation intents carry no APK URI and would dead-end in the relay,
  blocking the `PackageInstaller` session flow.
- An intent is a candidate when its MIME is
  `application/vnd.android.package-archive`, its scheme is `package`, or its path
  ends in `.apk`/`.apks`/`.xapk`/`.apkm`.
- The rewritten intent gets `FLAG_GRANT_READ_URI_PERMISSION` so the relay can
  still open the caller's `content://` URI.
- Parcel surgery rewrites only the `Intent` slot and appends the untouched tail
  (remaining transaction arguments) from a scratch `Parcel`; transaction size
  and position are restored on every early return.

## Relay activity

`SystemPackageInstallerActivity` extends plain `android.app.Activity` and uses
`@android:style/Theme.Translucent.NoTitleBar`. It must not extend
`BaseActivity`: `ThemeRegistry.applySaved()` reinstalls the opaque app theme
before the window exists, and AppCompat throws on a non-AppCompat theme. It
stages the URI into `cacheDir/installer_takeover/` (6-hour sweep) and opens
`SharedEntryActivity`, using a Toast rather than the Snackbar helper.

## History — installing the Zygisk module from the app (removed in 1.2.18)

`DefaultInstallerManager.installOrUpdateModule` extracts the bundled zip into
`cacheDir` and runs **one** root script (one `su -c`, 90 s cap) that:

1. publishes `/data/adb/mplite_target_pkg` and server-side `mkdir -p /data/adb/modules`;
2. tries the module manager CLI — `ksud module install`, `apd module install`
   (APatch: `/data/adb/ap/bin/apd`), `magisk --install-module` — each invoked by
   PATH lookup **and** by absolute path, because the shell this app spawns does
   not always inherit the manager's PATH;
3. if none of them left a `module.prop` behind, unzips the tree itself with
   `unzip` or the manager's `busybox`, copies it into
   `/data/adb/modules/mplite_installer_hook`, fixes ownership (`0:0`) and modes
   (`0755` dirs / `0644` files, `service.sh` `0755`), and strips CR from the
   scripts;
4. post-checks `module.prop`, drops stale `disable`/`remove`, writes `update`
   (reboot marker) and the takeover flag, then prints `INSTALLED_OK`.

Every step echoes `STEP:…` / `FAIL:…` / `WARN:…` markers. The app logs the whole
transcript under the `MPliteInstaller` tag and, on failure, opens a copyable
dialog with the transcript instead of a toast.

```bash
adb logcat -c
# tap the button, then:
adb logcat -d -s MPliteInstaller | grep -E "STEP:|FAIL:|WARN:|install result|status:"
```

**CRLF is fatal.** A module manager feeds `customize.sh` to a shell, so
`SKIPUNZIP=0\r` and `set_perm_recursive … 0644\r` abort or half-install the
module. The three text members stay LF in the repo and
`tools/build-zygisk-installer-hook.sh` rewrites any CRLF while packing;
`ZygiskModuleInstallScriptTest` fails the build if CR sneaks back into the
bundled asset.

KernelSU-family managers ship no Zygisk implementation. The card therefore
probes `/data/adb/modules/*/zygisk` (plus `*zygisk*` module ids) and appends
"no Zygisk provider detected" to the status line when nothing would load the
payload.

## History — hook safety (the Zygisk hook is gone; kept for the crash analysis)

The system_server hook is **inert by default**. `postServerSpecialize` returns
immediately unless `/data/adb/mplite_hook_experimental` exists, and it mirrors
that decision to `/data/adb/mplite_hook_state` (`loaded`, `inert`, `arming`,
`armed`, `no_jni_cache`, `no_libandroid`, `commit_failed`) because logcat
rotates away during boot — that file is how a boot is diagnosed.

### The zygote64 crash and what actually caused it

Two separate defects were found on the device, and the second one was the real
boot-killer:

1. **Hook placement.** The hook PLT-patched
   `android::AndroidRuntime::getJNIEnv()`, a symbol every zygote thread calls,
   and swapped `env->functions` per thread. A thread entering the call site while
   the stub was being written jumped into a half-written trampoline.
2. **C++ runtime inside zygote.** The payload was linked with
   `-static-libstdc++`, which put a complete libc++ into the module. On Android
   17 with Zygisk Next 1.5.3, merely *dlopen()ing* that payload broke Zygisk
   Next's own trampoline — **before the module's `onLoad` ran** (no state file,
   no module log). The fix was to drop the C++ runtime entirely: `main.cpp` is
   plain C-style with fixed buffers and the build links `-nostdlib++`
   (348 KB → 17 KB, one exported symbol).

Crash shape, from `logcat -b crash`:

```
Cmdline: zygote64
Cause: trying to execute non-executable memory.
#00 pc 0x110 <anonymous> / [anon:zn_alloc_small_objects]
#01..#04 /data/adb/modules/zygisksu/lib64/libzygisk.so
#05 libandroid_runtime.so (Zygote_nativeForkSystemServer+472)
```

Measured A/B on the same device/ROM, Zygisk Next healthy in both cases:

| Module payload | State | `Fatal signal` count after boot |
|---|---|---|
| libc++ build (348 KB) | enabled | 7 (zygote64 x4, init x1) |
| libc++ build | disabled | 0 |
| C-only build (17 KB) | **enabled** | **0** |

So a zygisk module for this stack must not bring a C++ runtime.
`tools/build-zygisk-installer-hook.sh` fails the build if the payload exports
more than 4 dynamic symbols, and `ZygiskModuleInstallScriptTest` fails it if the
bundled `.so` exceeds 64 KB or references `libc++_shared`.

## Installing on APatch / FolkPatch (NoMount)

`apd module install` uses **NoMount metainstall**: the new payload is written to
`/data/adb/modules_update/<id>/` and only merged into `/data/adb/modules/<id>/`
**on the next boot**. Two consequences:

- after an install, `module.prop` in `modules/` may already show the new version
  while `modules/` still holds the *previous* `.so` — verify with
  `md5sum /data/adb/modules/<id>/zygisk/arm64-v8a.so`, not with `module.prop`;
- an update does **not** clear an existing `disable` marker, so re-enable the
  module in the manager (or remove `modules/<id>/disable`) before rebooting to
  test a new payload.

## History — why LSPosed was tried (also removed in 1.2.18)

Two mechanisms were measured on this device (OnePlus PJZ110, ColorOS, Android 17,
SDK 37) before this one:

1. **Native zygisk PLT hook** — crashed zygote64 (see *Hook safety* above).
2. **Plain intent-filter** — impossible on this ROM. The platform pins
   `content://` APK VIEW intents to the system installer, verified with:

   ```bash
   $ adb shell cmd package resolve-activity -a android.intent.action.VIEW \
       -t application/vnd.android.package-archive \
       -c android.intent.category.DEFAULT \
       -d content://media/external/images/media/1
     ... isDefault=true
       packageName=com.android.packageinstaller        # not a chooser, not us
   ```

   MPlite *is* a candidate (`query-activities` lists both
   `SystemPackageInstallerActivity` and `SharedEntryActivity`), and
   `cmd package clear-package-preferred-activities com.android.packageinstaller`
   does not change the result. So no intent-filter can win; only rewriting the
   intent inside the system process can.

3. **Java hook inside system_server via LSPosed** (what ships):

   - `SystemInstallerXposedHook` implements `IXposedHookLoadPackage`, is named by
     `assets/xposed_init`, and hooks
     `com.android.server.wm.ActivityStarter.executeRequest(ActivityStarter$Request)I`
     — signature read from the device's own `services.jar` with `dexdump`, not
     guessed.
   - It rewrites `Request.intent` (a plain field) to point at
     `SystemPackageInstallerActivity` when the intent is an APK VIEW /
     INSTALL_PACKAGE, skipping launches whose package is already MPlite (no loop)
     and PackageInstaller session confirmations (no APK uri).
   - No native symbol is patched and no C++ runtime enters the process, so the
     zygote crash class of bug cannot occur here. Every failure path is caught and
     the original launch proceeds.
   - `XposedHelpers` work is wrapped per call; hook registration failure only logs
     (`MPliteInstallerHook` tag) and leaves system_server untouched.

   **Kill switch**: `/data/local/tmp/mplite_takeover_enabled` (0644), polled with a
   1 s cache. It is *not* in `/data/adb` because system_server (uid 1000) cannot
   read that 0700 root directory. Deleting the file stops interception within a
   second — no reboot. The settings card toggles exactly this file.

   **Package id**: the hook reads its own applicationId from
   `/data/local/tmp/mplite_target_pkg`, written by the app, so debug forks
   (`com.system.power.editorregression`) redirect to themselves.

   **R8 trap**: the hook class is referenced only by name inside `xposed_init`, so
   a release build without `-keep class …SystemInstallerXposedHook` strips it
   silently. `XposedHookWiringTest` asserts the keep rule, the `xposed_init`
   contents and the hook target, because on-device the class was simply absent
   from `classes*.dex` while everything else looked installed.

## Verified working hook (v1.2.16, device-verified)

`ActivityStarter.execute()` — the last stage before the request resolves its
ActivityInfo — is the correct hook point:

```java
XposedHelpers.findAndHookMethod(starter, "execute", new XC_MethodHook() {
    @Override protected void beforeHookedMethod(MethodHookParam param) {
        Object request = XposedHelpers.getObjectField(param.thisObject, "mRequest");
        Intent intent = (Intent) XposedHelpers.getObjectField(request, "intent");
        // ...filter... then mutate in place:
        intent.setPackage(self);
        intent.setComponent(new ComponentName(self, TARGET_CLS));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        XposedHelpers.setObjectField(request, "activityInfo", null);
        XposedHelpers.setObjectField(request, "resolveInfo", null);
    }
});
```

Two earlier attempts and why they failed (both reproduced on-device):

| Attempt | Failure |
|---|---|
| mutate `Request.intent` inside `executeRequest(Request)` | `ClassNotFoundException … OppoPackageInstaller.apk`: the request already held the platform installer's `activityInfo`, so AMS instantiated our activity in *its* process |
| cancel + `systemContext().startActivity(...)` | `FileUriExposedException: file:///sdcard/x.apk exposed beyond app` — system_server targets SDK 37 and may not send `file://` |

Measured result after the switch (OnePlus PJZ110, Android 17, LSPosed 2.2.2):

```
(system)[com.system.power,…] MPliteInstallerHook: ActivityStarter.execute() hooked
(system)[com.system.power,…] MPliteInstallerHook: redirected APK install intent to com.system.power uri=file
(system)[com.system.power,…] MPliteInstallerHook: redirected APK install intent to com.system.power uri=content
topResumedActivity=com.system.power/…ui.viewer.SharedEntryActivity
```

With `/data/local/tmp/mplite_takeover_enabled` deleted (1 s cache), the same
intent routes back to `com.rosan.installer.x.revived` and no redirect is logged —
i.e. turning the switch off returns the install to the previous installer instead
of swallowing it.

Not ported from InxLocker, deliberately:

- `PackageInstallerSession.generateInfoInternal` + `READ_INSTALLED_SESSION_PATHS`
  patch: only needed when relaying `CONFIRM_INSTALL` (session-id only, no APK
  uri). Our relay stages the file itself, so the permission patch is unnecessary
  surface.
- app-process hooks (`ContextWrapper.startActivity`): every launch still reaches
  `ActivityStarter`, and hooking apps would mean maintaining a growing scope list.
- `OplusPackageInstallInterceptManager` bypass: that class does not exist in this
  ROM's `services.jar` (checked all four dex files).

## Root-based takeover (no Xposed, no Zygisk)

The hook is gone. What ships instead is a root switch plus a watchdog module.

### Enabling is two steps, and that is not optional

Measured on device: with only `com.android.packageinstaller/.InstallStart`
disabled, `resolve-activity` returned `com.rosan.installer.x.revived` — the
user's previous third-party installer — so the tap still never reached MPlite.
The platform installer is pinned *while it is enabled*, which hides whoever is
next in line. So:

1. disable `.InstallStart`, verify through dumpsys;
2. re-probe the handler, and if it is now a third-party installer activity,
   disable that too and record it as `also_disabled` in the watchdog state;
3. only then report success.

With both disabled the intent resolves to `android`
(`ResolverActivity`, `isDefault=false`) and MPlite's
`SystemPackageInstallerActivity` — labelled *MPlite 安装接管* — is one of the
chooser entries. The user picks it once and taps "always".

Disabling the switch re-enables the platform entry first, then the recorded
competitor, then clears the state, so an interruption leaves the guard armed.

### The watchdog is the answer to "could this boot-loop?"

Disabling one entry activity cannot block `PackageInstallerService` (it lives in
system_server); the only real risk is an OEM component that starts
`.InstallStart` by explicit ComponentName getting `ActivityNotFoundException`.
The `watchdog_module/` APatch module removes the boot risk anyway:

| script | action |
|---|---|
| `post-fs-data.sh` | if `disabled_by_mplite=1`, increment `fail_count` |
| `service.sh` | `fail_count >= 2` → wait for `service check package`, `pm enable` the platform entry **and** `also_disabled`, confirm both through dumpsys, then clear |
| `boot-completed.sh` | healthy boot: `fail_count=0`, keep both flags |

State `/data/adb/mplite_watchdog/state` (`fail_count`, `disabled_by_mplite`,
`also_disabled`), log `watchdog.log`.

Device-verified, in boot order, without rebooting:

```
state(fail_count=2, also_disabled=com.rosan.../InstallerActivity)
service.sh -> "watchdog restored com.android.packageinstaller/.InstallStart and
               'com.rosan.../InstallerActivity' after 0 retries"
state -> 0/0/-      disabledComponents -> empty (both packages)
```

And through the real UI: switch off → both components enabled, state cleared;
switch on → both disabled, `also_disabled` recorded, `resolve-activity` → android.

### Pitfall that cost a debug cycle: never redirect `pm` to a file

```sh
pm enable "$C" >> /data/adb/mplite_watchdog/x.log 2>&1   # -> cmd: Failure calling
                                                         #    service package: Failed transaction (2147483646)
pm enable "$C" 2>&1 | head -2 > /tmp/out                 # -> Component ... new state: enabled
```

A watchdog that trusts its own exit path clears the state while the component
stays disabled. `service.sh` and `DefaultInstallerManager` therefore pipe `pm`
and verify through `dumpsys ... disabledComponents` before reporting success.

### Xposed footprint: deliberately removed

Any app with `QUERY_ALL_PACKAGES` can read `xposedmodule` / `xposedminversion`
meta-data and open the APK to find `assets/xposed_init` — 100% detectable
regardless of hook scope. `RootTakeoverWiringTest` now fails the build if any of
that returns: no `xposed*` meta-data, no `assets/xposed_init`, no hook class, no
`de.robv.android.xposed` dependency, and no Zygisk payload in assets.

## Build

```bash
export JAVA_HOME=/c/Users/Sky/Android/jdk-21
export ANDROID_HOME=/c/Users/Sky/AppData/Local/Android/Sdk
./gradlew :app:testFullDebugUnitTest \
  --tests "*RootTakeoverWiringTest*" \
  --tests "*StringGovernanceTest*" :app:assembleFullRelease
```

`RootTakeoverWiringTest` is the gate that keeps this honest. It fails the build if
any Xposed footprint comes back (`xposedmodule` / `xposedminversion` /
`xposeddescription` meta-data, `assets/xposed_init`, the hook class, the
`de.robv.android.xposed` dependency), if the Zygisk payload reappears in assets, if
the takeover stops verifying through `dumpsys ... disabledComponents`, if `pm` is
ever redirected to a file, if the watchdog stops waiting for the package service,
or if the probe order regresses to "probe once, then disable".

The APK/AAB itself carries no module archive: the watchdog is a separate APatch
module directory (`watchdog_module/`) the user installs once, and the app only
reports whether it is present.

## Verify a release carries no Xposed footprint

```bash
APK=app/build/outputs/apk/full/release/app-full-release.apk
unzip -l "$APK" | grep -E "xposed_init|mplite_installer_hook"        # must print nothing
aapt2 dump xmltree "$APK" --file AndroidManifest.xml | grep xposed     # must print nothing
unzip -p "$APK" 'classes*.dex' | strings | grep -c "de/robv/android/xposed"   # must print 0
```

On device, after flipping the switch:

```bash
adb shell su -c 'cat /data/adb/mplite_watchdog/state'          # disabled_by_mplite=1 + also_disabled
adb shell su -c 'dumpsys package com.android.packageinstaller | sed -n "/disabledComponents/,+1p"'
adb shell cmd package resolve-activity -a android.intent.action.VIEW \
  -t application/vnd.android.package-archive -c android.intent.category.DEFAULT \
  -d content://media/external/images/media/1 | grep packageName=    # packageName=android (chooser)
```

## Known limits

- The **install path** is device-verified (PJZ110, APatch/FolkPatch): `apd module
  install` accepted the archive, `INSTALLED_OK` was printed and the card switched
  to "reboot required".
- **Booting with the module enabled is device-verified clean** with the C-only
  payload (0 `Fatal signal` entries, Zygisk Next and LSPosed up).
- The **hook still never arms in a shipped build** (gated behind
  `/data/adb/mplite_hook_experimental`), so the takeover does not intercept
  anything yet. Nothing has observed a live install request being redirected.
- Only `arm64-v8a` and `armeabi-v7a` payloads ship; no `x86`/`x86_64`.
