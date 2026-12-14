// MPlite system installer takeover — Zygisk module.
//
// Written in C style with fixed buffers and NO C++ standard library on purpose.
// The first versions linked libc++ statically, which put a second C++ runtime
// inside zygote/system_server; on Android 17 with Zygisk Next 1.5.3 that was
// enough to break the host's PLT trampoline and kill zygote64 four boots in a
// row (SIGSEGV at Zygote_nativeForkSystemServer's getJNIEnv call, before this
// module's own onLoad ever ran). tools/build-zygisk-installer-hook.sh now links
// with -nostdlib++ and refuses any binary that exports more than a handful of
// dynamic symbols.
#include <jni.h>
#include <unistd.h>
#include <cstring>
#include <cstdio>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <android/log.h>

#include "zygisk.hpp"

#define LOG_TAG "MPliteInstallerHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kFlagPath = "/data/adb/mplite_takeover_enabled";
// Written by the app itself (DefaultInstallerManager) so the hook follows the
// real applicationId of whatever build is installed, including debug variants
// such as "com.system.power.editorregression".
constexpr const char *kTargetPkgPath = "/data/adb/mplite_target_pkg";
constexpr const char *kDefaultTargetPkg = "com.system.power";
constexpr const char *kTargetCls =
        "io.github.abdurazaaqmohammed.feature.apk.SystemPackageInstallerActivity";
// Written by the module itself at every specialize decision so a boot's outcome
// can be read from disk (logcat rotates away during boot). Values: loaded,
// inert, no_jni_cache, no_libandroid, arming, armed, commit_failed.
constexpr const char *kStatePath = "/data/adb/mplite_hook_state";

void writeHookState(const char *state) {
    FILE *fp = fopen(kStatePath, "w");
    if (fp == nullptr) return;
    fprintf(fp, "%s\n", state);
    fclose(fp);
}

JavaVM *gVm = nullptr;
jclass gAtmStubClass = nullptr;
jclass gParcelClass = nullptr;
jclass gIntentClass = nullptr;
jclass gComponentNameClass = nullptr;
jclass gUriClass = nullptr;

jmethodID gParcelObtainLong = nullptr;
jmethodID gParcelObtain = nullptr;
jmethodID gParcelRecycle = nullptr;
jmethodID gParcelDataPosition = nullptr;
jmethodID gParcelSetDataPosition = nullptr;
jmethodID gParcelDataSize = nullptr;
jmethodID gParcelSetDataSize = nullptr;
jmethodID gParcelReadInt = nullptr;
jmethodID gParcelReadString = nullptr;
jmethodID gParcelReadStrongBinder = nullptr;
jmethodID gParcelAppendFrom = nullptr;

jobject gIntentCreator = nullptr;
jmethodID gCreatorCreateFromParcel = nullptr;
jmethodID gIntentGetAction = nullptr;
jmethodID gIntentGetType = nullptr;
jmethodID gIntentGetData = nullptr;
jmethodID gIntentGetPackage = nullptr;
jmethodID gIntentSetPackage = nullptr;
jmethodID gIntentSetComponent = nullptr;
jmethodID gIntentAddFlags = nullptr;
jmethodID gIntentWriteToParcel = nullptr;

jmethodID gComponentNameInit = nullptr;
jmethodID gUriGetScheme = nullptr;
jmethodID gUriToString = nullptr;

bool gHooksReady = false;

// ---------------------------------------------------------------- strings --

constexpr int kStrCap = 512;

/** Fixed-capacity UTF-8 string. Replaces std::string so libc++ is not needed. */
struct Str {
    char buf[kStrCap];
    int len;
};

void strInit(Str *s) {
    s->buf[0] = '\0';
    s->len = 0;
}

void strSet(Str *s, const char *lit) {
    int n = 0;
    while (lit[n] != '\0' && n < kStrCap - 1) {
        s->buf[n] = lit[n];
        n++;
    }
    s->buf[n] = '\0';
    s->len = n;
}

/** Copies a Java string; a null jstring yields an empty Str. */
void strFromJstring(JNIEnv *env, jstring jstr, Str *out) {
    strInit(out);
    if (!jstr) return;
    const char *chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return;
    int n = 0;
    while (chars[n] != '\0' && n < kStrCap - 1) {
        out->buf[n] = chars[n];
        n++;
    }
    out->buf[n] = '\0';
    out->len = n;
    env->ReleaseStringUTFChars(jstr, chars);
}

void strLower(Str *s) {
    for (int i = 0; i < s->len; i++) {
        char c = s->buf[i];
        if (c >= 'A' && c <= 'Z') s->buf[i] = static_cast<char>(c - 'A' + 'a');
    }
}

bool isSpaceChar(char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\v' || c == '\f';
}

void strTrim(Str *s) {
    int begin = 0;
    while (begin < s->len && isSpaceChar(s->buf[begin])) begin++;
    int end = s->len;
    while (end > begin && isSpaceChar(s->buf[end - 1])) end--;
    if (begin > 0) {
        for (int i = 0; i < end - begin; i++) s->buf[i] = s->buf[begin + i];
    }
    s->len = end - begin;
    s->buf[s->len] = '\0';
}

bool strEqLit(const Str *s, const char *lit) {
    int n = static_cast<int>(strlen(lit));
    return s->len == n && memcmp(s->buf, lit, static_cast<size_t>(n)) == 0;
}

bool strEqStr(const Str *a, const Str *b) {
    return a->len == b->len && memcmp(a->buf, b->buf, static_cast<size_t>(a->len)) == 0;
}

bool strEndsWithIgnoreCase(const Str *s, const char *suffix) {
    int n = static_cast<int>(strlen(suffix));
    if (s->len < n) return false;
    const char *tail = s->buf + (s->len - n);
    for (int i = 0; i < n; i++) {
        char c = tail[i];
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        if (c != suffix[i]) return false;
    }
    return true;
}

/** Cuts everything from the first occurrence of `ch` (e.g. the query part). */
void strTruncateAtChar(Str *s, char ch) {
    for (int i = 0; i < s->len; i++) {
        if (s->buf[i] == ch) {
            s->len = i;
            s->buf[i] = '\0';
            return;
        }
    }
}

// Package names are [A-Za-z0-9_.] only; anything else in the override file is
// ignored so a corrupted file can never turn into a bogus ComponentName.
bool isValidPkgName(const Str *pkg) {
    if (pkg->len == 0 || pkg->len > 255) return false;
    if (pkg->buf[0] == '.' || pkg->buf[pkg->len - 1] == '.') return false;
    for (int i = 0; i < pkg->len; i++) {
        char c = pkg->buf[i];
        bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                  (c >= '0' && c <= '9') || c == '.' || c == '_';
        if (!ok) return false;
    }
    return true;
}

// The app writes its own package name to kTargetPkgPath, so the hook adapts to
// the installed build instead of hard-coding one applicationId. One tiny read
// per candidate startActivity transaction keeps it correct if the file is
// written after boot (module installed while the flag was already on).
void resolveTargetPkg(Str *out) {
    strSet(out, kDefaultTargetPkg);
    FILE *fp = fopen(kTargetPkgPath, "r");
    if (!fp) return;

    char buf[256];
    size_t n = fread(buf, 1, sizeof(buf) - 1, fp);
    fclose(fp);
    buf[n] = '\0';

    Str pkg;
    strInit(&pkg);
    int i = 0;
    while (buf[i] != '\0' && i < kStrCap - 1) {
        pkg.buf[i] = buf[i];
        i++;
    }
    pkg.buf[i] = '\0';
    pkg.len = i;
    strTrim(&pkg);
    if (isValidPkgName(&pkg)) *out = pkg;
}

/** True when the intent asks the system to install an APK. */
bool isInstallIntent(JNIEnv *env, jobject intent, const Str *targetPkg) {
    if (!intent) return false;

    Str action;
    jstring jAction = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetAction));
    strFromJstring(env, jAction, &action);
    if (jAction) env->DeleteLocalRef(jAction);

    // PackageInstaller session confirmations (CONFIRM_INSTALL) are deliberately
    // NOT intercepted: they carry no APK URI and would dead-end in the takeover
    // Activity, blocking the system session flow.
    if (!strEqLit(&action, "android.intent.action.VIEW") &&
        !strEqLit(&action, "android.intent.action.INSTALL_PACKAGE")) {
        return false;
    }

    Str pkg;
    jstring jPkg = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetPackage));
    strFromJstring(env, jPkg, &pkg);
    if (jPkg) env->DeleteLocalRef(jPkg);
    if (strEqStr(&pkg, targetPkg)) return false;

    Str mime;
    jstring jType = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetType));
    strFromJstring(env, jType, &mime);
    if (jType) env->DeleteLocalRef(jType);
    strLower(&mime);
    if (strEqLit(&mime, "application/vnd.android.package-archive")) return true;

    jobject jUri = env->CallObjectMethod(intent, gIntentGetData);
    if (!jUri) return false;

    Str scheme;
    jstring jScheme = static_cast<jstring>(env->CallObjectMethod(jUri, gUriGetScheme));
    strFromJstring(env, jScheme, &scheme);
    if (jScheme) env->DeleteLocalRef(jScheme);
    strLower(&scheme);
    if (strEqLit(&scheme, "package")) {
        env->DeleteLocalRef(jUri);
        return true;
    }

    Str uriStr;
    jstring jUriStr = static_cast<jstring>(env->CallObjectMethod(jUri, gUriToString));
    strFromJstring(env, jUriStr, &uriStr);
    if (jUriStr) env->DeleteLocalRef(jUriStr);
    env->DeleteLocalRef(jUri);

    strTruncateAtChar(&uriStr, '?');
    if (strEndsWithIgnoreCase(&uriStr, ".apk") ||
        strEndsWithIgnoreCase(&uriStr, ".apks") ||
        strEndsWithIgnoreCase(&uriStr, ".xapk") ||
        strEndsWithIgnoreCase(&uriStr, ".apkm")) {
        return true;
    }
    return false;
}

void maybeRewriteAtmTransaction(JNIEnv *env, jobject binderObj, jlong dataObj) {
    if (!gHooksReady || dataObj == 0 || binderObj == nullptr) return;
    if (access(kFlagPath, F_OK) != 0) return;
    if (!env->IsInstanceOf(binderObj, gAtmStubClass)) return;

    jobject parcel = env->CallStaticObjectMethod(gParcelClass, gParcelObtainLong, dataObj);
    if (env->ExceptionCheck() || !parcel) {
        env->ExceptionClear();
        return;
    }

    jint origPos = env->CallIntMethod(parcel, gParcelDataPosition);
    jint totalSize = env->CallIntMethod(parcel, gParcelDataSize);
    if (totalSize <= origPos + 16) {
        env->DeleteLocalRef(parcel);
        return;
    }

    // Header: strictModePolicy (int) + interface descriptor (String16)
    env->CallIntMethod(parcel, gParcelReadInt);
    Str desc;
    jstring jDesc = static_cast<jstring>(env->CallObjectMethod(parcel, gParcelReadString));
    strFromJstring(env, jDesc, &desc);
    if (jDesc) env->DeleteLocalRef(jDesc);

    if (env->ExceptionCheck() || !strEqLit(&desc, "android.app.IActivityTaskManager")) {
        env->ExceptionClear();
        env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
        env->DeleteLocalRef(parcel);
        return;
    }

    // Arg 1: IApplicationThread caller (IBinder)
    jobject callerBinder = env->CallObjectMethod(parcel, gParcelReadStrongBinder);
    if (callerBinder) env->DeleteLocalRef(callerBinder);

    // Arg 2: callingPackage (String)
    Str callingPkg;
    jstring jCallingPkg = static_cast<jstring>(env->CallObjectMethod(parcel, gParcelReadString));
    strFromJstring(env, jCallingPkg, &callingPkg);
    if (jCallingPkg) env->DeleteLocalRef(jCallingPkg);

    Str targetPkg;
    resolveTargetPkg(&targetPkg);

    if (env->ExceptionCheck() || strEqStr(&callingPkg, &targetPkg)) {
        env->ExceptionClear();
        env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
        env->DeleteLocalRef(parcel);
        return;
    }

    // Arg 3 (Android 11+): callingFeatureId (nullable String)
    jstring jFeatureId = static_cast<jstring>(env->CallObjectMethod(parcel, gParcelReadString));
    if (jFeatureId) env->DeleteLocalRef(jFeatureId);

    // Arg 4: TypedObject presence flag (1 == non-null Intent)
    jint hasIntent = env->CallIntMethod(parcel, gParcelReadInt);
    if (env->ExceptionCheck() || hasIntent != 1) {
        env->ExceptionClear();
        env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
        env->DeleteLocalRef(parcel);
        return;
    }

    jint intentStartPos = env->CallIntMethod(parcel, gParcelDataPosition);
    jobject intent = env->CallObjectMethod(gIntentCreator, gCreatorCreateFromParcel, parcel);
    if (env->ExceptionCheck() || !intent) {
        env->ExceptionClear();
        env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
        env->DeleteLocalRef(parcel);
        return;
    }

    jint intentEndPos = env->CallIntMethod(parcel, gParcelDataPosition);

    if (isInstallIntent(env, intent, &targetPkg) && !env->ExceptionCheck()) {
        jstring jTargetPkg = env->NewStringUTF(targetPkg.buf);
        jstring jTargetCls = env->NewStringUTF(kTargetCls);
        jobject comp = env->NewObject(gComponentNameClass, gComponentNameInit, jTargetPkg, jTargetCls);

        env->CallObjectMethod(intent, gIntentSetPackage, jTargetPkg);
        env->CallObjectMethod(intent, gIntentSetComponent, comp);
        // FLAG_GRANT_READ_URI_PERMISSION = 0x00000001
        env->CallObjectMethod(intent, gIntentAddFlags, static_cast<jint>(0x00000001));

        jint curSize = env->CallIntMethod(parcel, gParcelDataSize);
        jint tailLen = curSize - intentEndPos;
        jobject tailParcel = nullptr;
        if (tailLen > 0) {
            tailParcel = env->CallStaticObjectMethod(gParcelClass, gParcelObtain);
            if (tailParcel) {
                env->CallVoidMethod(tailParcel, gParcelAppendFrom, parcel, intentEndPos, tailLen);
            }
        }

        env->CallVoidMethod(parcel, gParcelSetDataSize, intentStartPos);
        env->CallVoidMethod(parcel, gParcelSetDataPosition, intentStartPos);
        env->CallVoidMethod(intent, gIntentWriteToParcel, parcel, static_cast<jint>(0));

        if (tailParcel && tailLen > 0) {
            env->CallVoidMethod(parcel, gParcelAppendFrom, tailParcel, static_cast<jint>(0), tailLen);
            env->CallVoidMethod(tailParcel, gParcelRecycle);
            env->DeleteLocalRef(tailParcel);
        }

        env->DeleteLocalRef(comp);
        env->DeleteLocalRef(jTargetCls);
        env->DeleteLocalRef(jTargetPkg);

        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        } else {
            LOGI("Redirected package install Intent from %s to %s", callingPkg.buf, targetPkg.buf);
        }
    }

    env->ExceptionClear();
    env->DeleteLocalRef(intent);
    env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
    env->DeleteLocalRef(parcel);
}

// --------------------------------------------------- JNI table interception --

using GetJNIEnv_t = JNIEnv *(*)();
GetJNIEnv_t origGetJNIEnv = nullptr;

using CallBooleanMethodV_t = jboolean (*)(JNIEnv *, jobject, jmethodID, va_list);
CallBooleanMethodV_t origCallBooleanMethodV = nullptr;
jmethodID gExecTransactMethod = nullptr;
JNINativeInterface gPatchedJniTable;
bool gJniTablePatched = false;

jboolean hookedCallBooleanMethodV(JNIEnv *env, jobject obj, jmethodID methodID, va_list args) {
    if (gHooksReady && methodID == gExecTransactMethod && obj != nullptr) {
        va_list argsCopy;
        va_copy(argsCopy, args);
        [[maybe_unused]] jint code = va_arg(argsCopy, jint);
        jlong dataObj = va_arg(argsCopy, jlong);
        [[maybe_unused]] jlong replyObj = va_arg(argsCopy, jlong);
        [[maybe_unused]] jint flags = va_arg(argsCopy, jint);
        va_end(argsCopy);

        maybeRewriteAtmTransaction(env, obj, dataObj);
    }
    return origCallBooleanMethodV(env, obj, methodID, args);
}

JNIEnv *hookedGetJNIEnv() {
    JNIEnv *env = origGetJNIEnv ? origGetJNIEnv() : nullptr;
    if (env && gHooksReady && !gJniTablePatched && env->functions) {
        memcpy(&gPatchedJniTable, env->functions, sizeof(JNINativeInterface));
        origCallBooleanMethodV = env->functions->CallBooleanMethodV;
        gPatchedJniTable.CallBooleanMethodV = hookedCallBooleanMethodV;
        gJniTablePatched = true;
    }
    if (env && gJniTablePatched) {
        env->functions = &gPatchedJniTable;
    }
    return env;
}

bool initJniCache(JNIEnv *env) {
    jclass atmStub = env->FindClass("android/app/IActivityTaskManager$Stub");
    if (!atmStub) {
        env->ExceptionClear();
        return false;
    }
    gAtmStubClass = static_cast<jclass>(env->NewGlobalRef(atmStub));
    env->DeleteLocalRef(atmStub);

    jclass binderCls = env->FindClass("android/os/Binder");
    if (!binderCls) {
        env->ExceptionClear();
        return false;
    }
    gExecTransactMethod = env->GetMethodID(binderCls, "execTransact", "(IJJI)Z");
    env->DeleteLocalRef(binderCls);
    if (!gExecTransactMethod) {
        env->ExceptionClear();
        return false;
    }

    jclass parcelCls = env->FindClass("android/os/Parcel");
    gParcelClass = static_cast<jclass>(env->NewGlobalRef(parcelCls));
    env->DeleteLocalRef(parcelCls);

    gParcelObtainLong = env->GetStaticMethodID(gParcelClass, "obtain", "(J)Landroid/os/Parcel;");
    gParcelObtain = env->GetStaticMethodID(gParcelClass, "obtain", "()Landroid/os/Parcel;");
    gParcelRecycle = env->GetMethodID(gParcelClass, "recycle", "()V");
    gParcelDataPosition = env->GetMethodID(gParcelClass, "dataPosition", "()I");
    gParcelSetDataPosition = env->GetMethodID(gParcelClass, "setDataPosition", "(I)V");
    gParcelDataSize = env->GetMethodID(gParcelClass, "dataSize", "()I");
    gParcelSetDataSize = env->GetMethodID(gParcelClass, "setDataSize", "(I)V");
    gParcelReadInt = env->GetMethodID(gParcelClass, "readInt", "()I");
    gParcelReadString = env->GetMethodID(gParcelClass, "readString", "()Ljava/lang/String;");
    gParcelReadStrongBinder = env->GetMethodID(gParcelClass, "readStrongBinder", "()Landroid/os/IBinder;");
    gParcelAppendFrom = env->GetMethodID(gParcelClass, "appendFrom", "(Landroid/os/Parcel;II)V");

    jclass intentCls = env->FindClass("android/content/Intent");
    gIntentClass = static_cast<jclass>(env->NewGlobalRef(intentCls));
    env->DeleteLocalRef(intentCls);

    jfieldID creatorField = env->GetStaticFieldID(gIntentClass, "CREATOR", "Landroid/os/Parcelable$Creator;");
    jobject creatorObj = env->GetStaticObjectField(gIntentClass, creatorField);
    gIntentCreator = env->NewGlobalRef(creatorObj);
    env->DeleteLocalRef(creatorObj);

    jclass creatorCls = env->FindClass("android/os/Parcelable$Creator");
    gCreatorCreateFromParcel = env->GetMethodID(creatorCls, "createFromParcel", "(Landroid/os/Parcel;)Ljava/lang/Object;");
    env->DeleteLocalRef(creatorCls);

    gIntentGetAction = env->GetMethodID(gIntentClass, "getAction", "()Ljava/lang/String;");
    gIntentGetType = env->GetMethodID(gIntentClass, "getType", "()Ljava/lang/String;");
    gIntentGetData = env->GetMethodID(gIntentClass, "getData", "()Landroid/net/Uri;");
    gIntentGetPackage = env->GetMethodID(gIntentClass, "getPackage", "()Ljava/lang/String;");
    gIntentSetPackage = env->GetMethodID(gIntentClass, "setPackage", "(Ljava/lang/String;)Landroid/content/Intent;");
    gIntentSetComponent = env->GetMethodID(gIntentClass, "setComponent", "(Landroid/content/ComponentName;)Landroid/content/Intent;");
    gIntentAddFlags = env->GetMethodID(gIntentClass, "addFlags", "(I)Landroid/content/Intent;");
    gIntentWriteToParcel = env->GetMethodID(gIntentClass, "writeToParcel", "(Landroid/os/Parcel;I)V");

    jclass compCls = env->FindClass("android/content/ComponentName");
    gComponentNameClass = static_cast<jclass>(env->NewGlobalRef(compCls));
    env->DeleteLocalRef(compCls);
    gComponentNameInit = env->GetMethodID(gComponentNameClass, "<init>", "(Ljava/lang/String;Ljava/lang/String;)V");

    jclass uriCls = env->FindClass("android/net/Uri");
    gUriClass = static_cast<jclass>(env->NewGlobalRef(uriCls));
    env->DeleteLocalRef(uriCls);
    gUriGetScheme = env->GetMethodID(gUriClass, "getScheme", "()Ljava/lang/String;");
    gUriToString = env->GetMethodID(gUriClass, "toString", "()Ljava/lang/String;");

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }

    return gParcelObtainLong && gParcelObtain && gParcelRecycle &&
           gParcelDataPosition && gParcelSetDataPosition &&
           gParcelDataSize && gParcelSetDataSize &&
           gParcelReadInt && gParcelReadString &&
           gParcelReadStrongBinder && gParcelAppendFrom &&
           gIntentCreator && gCreatorCreateFromParcel &&
           gIntentGetAction && gIntentGetType && gIntentGetData &&
           gIntentGetPackage && gIntentSetPackage &&
           gIntentSetComponent && gIntentAddFlags && gIntentWriteToParcel &&
           gComponentNameInit && gUriGetScheme && gUriToString;
}

bool findLibDeviceAndInode(const char *targetName, dev_t *outDev, ino_t *outInode) {
    FILE *fp = fopen("/proc/self/maps", "r");
    if (!fp) return false;
    char line[512];
    while (fgets(line, sizeof(line), fp)) {
        if (strstr(line, targetName) != nullptr) {
            unsigned long start, end, offset, inode;
            unsigned int devMajor, devMinor;
            if (sscanf(line, "%lx-%lx %*4s %lx %x:%x %lu",
                       &start, &end, &offset, &devMajor, &devMinor, &inode) == 6) {
                if (inode != 0) {
                    *outDev = makedev(devMajor, devMinor);
                    *outInode = static_cast<ino_t>(inode);
                    fclose(fp);
                    return true;
                }
            }
        }
    }
    fclose(fp);
    return false;
}

class MPliteInstallerModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
        env->GetJavaVM(&gVm);
        writeHookState("loaded");
    }

    void preAppSpecialize([[maybe_unused]] zygisk::AppSpecializeArgs *args) override {
        // Only hook system_server; unload immediately in regular app processes
        api->setOption(this, zygisk::Option::DLCLOSE_MODULE_LIBRARY);
    }

    void postServerSpecialize([[maybe_unused]] const zygisk::ServerSpecializeArgs *args) override {
        // CRASH-SAFE DEFAULT. The getJNIEnv PLT hook below is a hot symbol: every
        // zygote thread calls it, and Zygisk Next's PLT rewrite is not atomic
        // against those callers. On Android 17 (Zygisk Next 1.5.3) that killed
        // zygote64 four boots in a row (SIGSEGV SEGV_ACCERR "trying to execute
        // non-executable memory" right at Zygote_nativeForkSystemServer's
        // getJNIEnv call), and Zygisk Next then disabled itself. Loading this
        // module must never be able to do that, so the hook only runs when the
        // user has explicitly created the experimental flag file.
        //
        // The decision is mirrored to kStatePath because logcat rotates away
        // during boot: reading that file is how a boot is diagnosed.
        if (access("/data/adb/mplite_hook_experimental", F_OK) != 0) {
            LOGI("MPlite installer hook inert: /data/adb/mplite_hook_experimental absent");
            writeHookState("inert");
            return;
        }
        LOGI("MPlite installer hook experimental flag present, continuing");
        writeHookState("arming");

        if (!initJniCache(env)) {
            LOGE("Failed to initialize JNI cache in system_server");
            writeHookState("no_jni_cache");
            return;
        }

        dev_t dev = 0;
        ino_t inode = 0;
        if (!findLibDeviceAndInode("libandroid_runtime.so", &dev, &inode)) {
            LOGE("Could not locate libandroid_runtime.so in /proc/self/maps");
            writeHookState("no_libandroid");
            return;
        }

        LOGI("Registering getJNIEnv PLT hook (dev=%llu ino=%llu)",
             static_cast<unsigned long long>(dev), static_cast<unsigned long long>(inode));
        api->pltHookRegister(dev, inode, "_ZN7android14AndroidRuntime9getJNIEnvEv",
                             reinterpret_cast<void *>(hookedGetJNIEnv),
                             reinterpret_cast<void **>(&origGetJNIEnv));
        if (api->pltHookCommit()) {
            gHooksReady = true;
            writeHookState("armed");
            LOGI("MPlite system_server installer hook armed successfully");
        } else {
            writeHookState("commit_failed");
            LOGE("pltHookCommit failed for libandroid_runtime.so");
        }
    }

private:
    zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
};

} // namespace

REGISTER_ZYGISK_MODULE(MPliteInstallerModule)
