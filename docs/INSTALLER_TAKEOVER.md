# System install takeover (Zygisk)

Routes system package-install `Intent`s to MPlite instead of the OEM installer,
without freezing or disabling the OEM installer. The hook lives in
`system_server`; the app side is a settings switch plus a translucent relay
activity.

## Pieces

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

## Installing the module from the app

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

## Hook safety (read before enabling anything)

The system_server hook is **inert by default**. `postServerSpecialize` returns
immediately unless `/data/adb/mplite_hook_experimental` exists, and it logs
`MPlite installer hook inert: … absent` so the decision is visible in logcat.

Why: the previous version PLT-hooked `android::AndroidRuntime::getJNIEnv()` to
swap `env->functions` per thread. Every zygote thread calls that symbol, and the
PLT rewrite is not atomic against those callers, so a thread that entered the
call site mid-patch jumped into a half-written trampoline. On Android 17 with
Zygisk Next 1.5.3 that killed `zygote64` on four consecutive boots:

```
Cmdline: zygote64
Cause: trying to execute non-executable memory.
#00 pc 0x110 <anonymous>
#01..#04 <anonymous>     <- Zygisk Next PLT trampoline
#05 libandroid_runtime.so (com_android_internal_os_Zygote_nativeForkSystemServer+472)
```

The fifth boot only succeeded because Zygisk Next detected the crash and
disabled Zygisk for the rest of that boot (`Stop zygisk due to crash` in its
card), which also takes every other Zygisk module down with it.

Measured A/B on the same device/ROM:

| Module state | `logcat -b crash \| grep -c "Fatal signal"` after boot |
|---|---|
| enabled | 7 (zygote64 x4, init x1, plus dumps) |
| disabled | 0 |

So the module must never arm the hook on its own. A future interception has to
avoid patching a symbol that every thread calls (options considered: hooking a
function only binder threads reach, or `RegisterNatives` on
`android.os.Binder.execTransact`); until that is written and tested boot by
boot, the flag stays off and the card says so as its primary status.

## Build

```bash
# Zygisk module + asset zip (needs the NDK; .so output is deterministic)
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865"
bash tools/build-zygisk-installer-hook.sh

# App
export JAVA_HOME=/c/Users/Sky/Android/jdk-21
export ANDROID_HOME=/c/Users/Sky/AppData/Local/Android/Sdk
./gradlew :app:testFullDebugUnitTest --tests "*StringGovernanceTest*" \
  --tests "*ZygiskModuleInstallScriptTest*" :app:assembleFullRelease
```

`ZygiskModuleInstallScriptTest` is the gate that keeps this card honest: it
builds the install script through the same method the app uses, checks every
marker, runs it through `sh -n`, and re-opens the bundled asset to prove its
text members are LF-only and that `module.prop`'s `id` matches the directory
the app installs into.

The zip must be packed with POSIX relative paths
(`module.prop`, `customize.sh`, `service.sh`, `zygisk/*.so`): the module manager
unzips it as the module root. `tools/build-zygisk-installer-hook.sh` does this
and refuses nothing else — the member list is fixed in the script.

## Verify an APK actually carries the module

```bash
unzip -p app/build/outputs/apk/full/release/app-full-release.apk \
  assets/mplite_installer_hook.zip | sha256sum
sha256sum app/src/main/assets/mplite_installer_hook.zip
```

Both digests must match. The `.so` files self-identify the contract:
`llvm-nm --dynamic --defined-only` must show `zygisk_module_entry`, and the
binary must contain `mplite_target_pkg` and no `CONFIRM_INSTALL`.

## Known limits

- The **install path** is device-verified (PJZ110, APatch/FolkPatch 1.2.10):
  `apd module install` accepted the archive, `INSTALLED_OK` was printed and the
  card switched to "reboot required".
- The **hook never arms in a shipped build**: it is gated behind
  `/data/adb/mplite_hook_experimental` because arming it crashed zygote64 (see
  *Hook safety*). The takeover does not intercept anything yet.
- Nothing has yet observed a live install request being redirected, i.e. no run
  has confirmed a working redirect in logcat.
- Only `arm64-v8a` and `armeabi-v7a` payloads ship; no `x86`/`x86_64`.
