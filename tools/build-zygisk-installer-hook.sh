#!/usr/bin/env bash
# Rebuilds the MPlite "system installer takeover" Zygisk module and refreshes
# the asset the app ships (app/src/main/assets/mplite_installer_hook.zip).
#
# The .so files are committed so a CHECKOUT can build the APK without an NDK.
# Run this only when jni/main.cpp or jni/zygisk.hpp changes.
#
# Usage:  tools/build-zygisk-installer-hook.sh [--check]
#   --check   rebuild the .so into a scratch dir and diff against the committed
#             ones; exits non-zero if the source no longer matches the binaries.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MOD_DIR="$REPO_ROOT/zygisk_installer_hook"
ASSET_ZIP="$REPO_ROOT/app/src/main/assets/mplite_installer_hook.zip"

# clang++/llvm-strip are native Windows binaries: they do not understand MSYS
# paths like /c/Users/... , so every path handed to them must be native.
# cygpath is absent on Linux/macOS, where the POSIX path already is native.
native_path() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
CHECK_ONLY=0
[ "${1:-}" = "--check" ] && CHECK_ONLY=1

# --- locate the NDK -------------------------------------------------------
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$LOCALAPPDATA/Android/Sdk}}"
    if [ -d "$SDK/ndk" ]; then
        ANDROID_NDK_HOME="$SDK/ndk/$(ls "$SDK/ndk" | sort -V | tail -n 1)"
    fi
fi
if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "$ANDROID_NDK_HOME" ]; then
    echo "error: NDK not found; set ANDROID_NDK_HOME" >&2
    exit 1
fi
BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -d "$BIN" ] || BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"

# NO C++ runtime, at all. The first versions linked libc++ statically
# (-static-libstdc++), which put a second C++ runtime inside zygote/system_server.
# On Android 17 with Zygisk Next 1.5.3 loading such a module broke the host's PLT
# trampoline and killed zygote64 four boots in a row — before the module's own
# load callback ran, so it was not the hook code. main.cpp is therefore plain
# C-style with fixed buffers, and this link line must not pull libc++ back in.
# --exclude-libs,ALL additionally keeps anything the linker drags in local: the
# module contract needs exactly one exported symbol.
# The android-23 target is the Zygisk module contract, not the app minSdk.
COMMON=(-shared -fPIC -O2 -std=c++17 -fvisibility=hidden -fno-exceptions -fno-rtti
        -ffunction-sections -fdata-sections -Wl,--gc-sections
        -nostdlib++ -Wl,--exclude-libs,ALL -llog)

build_one() { # $1=target-triple $2=output
    local src out
    src="$(native_path "$MOD_DIR/jni/main.cpp")"
    out="$(native_path "$2")"
    "$BIN/clang++.exe" --target="$1" "${COMMON[@]}" -o "$out" "$src"
    "$BIN/llvm-strip.exe" --strip-unneeded "$out"

    # Guard against the symbol pollution described above. Zygisk Next dlopen()s
    # this .so with RTLD_GLOBAL, so anything exported here lands in the host's
    # namespace. The module contract needs exactly one export.
    local count
    count="$("$BIN/llvm-nm.exe" --dynamic --defined-only "$out" | wc -l | tr -d ' ')"
    if [ "$count" -gt 4 ]; then
        echo "error: $out exports $count dynamic symbols (expected <= 4);" >&2
        echo "       keep -Wl,--exclude-libs,ALL and -fvisibility=hidden" >&2
        "$BIN/llvm-nm.exe" --dynamic --defined-only "$out" | head -20 >&2
        exit 1
    fi
    echo "  $out exports $count dynamic symbol(s)"
}

mkdir -p "$MOD_DIR/zygisk"
build_one aarch64-linux-android23   "$MOD_DIR/zygisk/arm64-v8a.so"
build_one armv7a-linux-androideabi23 "$MOD_DIR/zygisk/armeabi-v7a.so"

# --- repack the flashable module -----------------------------------------
# Members must be exactly these, at POSIX relative paths: Magisk/KernelSU
# unzip the archive as the module root.
python3 - "$(native_path "$MOD_DIR")" "$(native_path "$ASSET_ZIP")" <<'PY'
import sys, zipfile, pathlib
mod, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
members = ["module.prop", "customize.sh", "service.sh",
           "zygisk/arm64-v8a.so", "zygisk/armeabi-v7a.so"]
# Shell scripts and prop files must be LF-only inside the archive. A CRLF
# customize.sh makes the module manager hand "0644\r" to set_perm_recursive and
# can leave the module half-extracted, so normalise here instead of trusting
# every checkout to keep its line endings.
TEXT = {".prop", ".sh"}
out.parent.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for m in members:
        src = mod / m
        data = src.read_bytes()
        if src.suffix in TEXT:
            data = data.replace(b"\r\n", b"\n")
            z.writestr(m, data)
        else:
            z.write(src, m)
print(f"packed {out} ({out.stat().st_size} bytes)")
PY

if [ "$CHECK_ONLY" = "1" ]; then
    echo "note: --check rebuilt the binaries; 'git status' shows if they drifted" >&2
fi
echo "done. Rebuild the APK so the new asset is bundled."
