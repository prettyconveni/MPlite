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

## Build

```bash
# Zygisk module + asset zip (needs the NDK; .so output is deterministic)
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865"
bash tools/build-zygisk-installer-hook.sh

# App
export JAVA_HOME=/c/Users/Sky/Android/jdk-21
export ANDROID_HOME=/c/Users/Sky/AppData/Local/Android/Sdk
./gradlew :app:testFullDebugUnitTest --tests "*StringGovernanceTest*" :app:assembleFullRelease
```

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

- Compiled and statically verified (ELF class/machine, exports, embedded
  strings, asset digests, manifest theme) but **not** yet exercised on a device
  with a live install request.
- Only `arm64-v8a` and `armeabi-v7a` payloads ship; no `x86`/`x86_64`.
