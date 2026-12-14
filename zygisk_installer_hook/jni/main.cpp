#include <jni.h>
#include <unistd.h>
#include <cstring>
#include <cstdio>
#include <string>
#include <algorithm>
#include <cctype>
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
constexpr const char *kTargetCls = "io.github.abdurazaaqmohammed.feature.apk.SystemPackageInstallerActivity";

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

std::string toLower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return s;
}

bool endsWithIgnoreCase(const std::string &str, const std::string &suffix) {
    if (str.size() < suffix.size()) return false;
    std::string tail = toLower(str.substr(str.size() - suffix.size()));
    return tail == suffix;
}

std::string trim(const std::string &s) {
    size_t begin = 0;
    while (begin < s.size() && std::isspace(static_cast<unsigned char>(s[begin]))) begin++;
    size_t end = s.size();
    while (end > begin && std::isspace(static_cast<unsigned char>(s[end - 1]))) end--;
    return s.substr(begin, end - begin);
}

// Package names are [A-Za-z0-9_.] only; anything else in the override file is
// ignored so a corrupted file can never turn into a bogus ComponentName.
bool isValidPkgName(const std::string &pkg) {
    if (pkg.empty() || pkg.size() > 255 || pkg.front() == '.' || pkg.back() == '.') return false;
    for (unsigned char c : pkg) {
        if (!(std::isalnum(c) || c == '.' || c == '_')) return false;
    }
    return true;
}

// The app writes its own package name to kTargetPkgPath, so the hook adapts to
// the installed build instead of hard-coding one applicationId. One tiny read
// per candidate startActivity transaction keeps it correct if the file is
// written after boot (module installed while the flag was already on).
std::string resolveTargetPkg() {
    FILE *fp = std::fopen(kTargetPkgPath, "r");
    if (!fp) return kDefaultTargetPkg;

    char buf[256];
    size_t n = std::fread(buf, 1, sizeof(buf) - 1, fp);
    std::fclose(fp);
    buf[n] = '\0';

    std::string pkg = trim(std::string(buf, n));
    if (!isValidPkgName(pkg)) return kDefaultTargetPkg;
    return pkg;
}

std::string jstringToStd(JNIEnv *env, jstring jstr) {
    if (!jstr) return "";
    const char *chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

bool isInstallIntent(JNIEnv *env, jobject intent, const std::string &targetPkg) {
    if (!intent) return false;

    jstring jAction = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetAction));
    std::string action = jstringToStd(env, jAction);
    if (jAction) env->DeleteLocalRef(jAction);

    // PackageInstaller session confirmations (CONFIRM_INSTALL) are deliberately
    // NOT intercepted: they carry no APK URI and would dead-end in the takeover
    // Activity, blocking the system session flow.
    if (action != "android.intent.action.VIEW" &&
        action != "android.intent.action.INSTALL_PACKAGE") {
        return false;
    }

    jstring jPkg = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetPackage));
    std::string pkg = jstringToStd(env, jPkg);
    if (jPkg) env->DeleteLocalRef(jPkg);
    if (pkg == targetPkg) {
        return false;
    }

    jstring jType = static_cast<jstring>(env->CallObjectMethod(intent, gIntentGetType));
    std::string mime = toLower(jstringToStd(env, jType));
    if (jType) env->DeleteLocalRef(jType);
    if (mime == "application/vnd.android.package-archive") {
        return true;
    }

    jobject jUri = env->CallObjectMethod(intent, gIntentGetData);
    if (!jUri) return false;

    jstring jScheme = static_cast<jstring>(env->CallObjectMethod(jUri, gUriGetScheme));
    std::string scheme = toLower(jstringToStd(env, jScheme));
    if (jScheme) env->DeleteLocalRef(jScheme);
    if (scheme == "package") {
        env->DeleteLocalRef(jUri);
        return true;
    }

    jstring jUriStr = static_cast<jstring>(env->CallObjectMethod(jUri, gUriToString));
    std::string uriStr = jstringToStd(env, jUriStr);
    if (jUriStr) env->DeleteLocalRef(jUriStr);
    env->DeleteLocalRef(jUri);

    size_t qPos = uriStr.find('?');
    std::string pathPart = (qPos == std::string::npos) ? uriStr : uriStr.substr(0, qPos);
    if (endsWithIgnoreCase(pathPart, ".apk") ||
        endsWithIgnoreCase(pathPart, ".apks") ||
        endsWithIgnoreCase(pathPart, ".xapk") ||
        endsWithIgnoreCase(pathPart, ".apkm")) {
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
    jstring jDesc = static_cast<jstring>(env->CallObjectMethod(parcel, gParcelReadString));
    std::string desc = jstringToStd(env, jDesc);
    if (jDesc) env->DeleteLocalRef(jDesc);

    if (env->ExceptionCheck() || desc != "android.app.IActivityTaskManager") {
        env->ExceptionClear();
        env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
        env->DeleteLocalRef(parcel);
        return;
    }

    // Arg 1: IApplicationThread caller (IBinder)
    jobject callerBinder = env->CallObjectMethod(parcel, gParcelReadStrongBinder);
    if (callerBinder) env->DeleteLocalRef(callerBinder);

    // Arg 2: callingPackage (String)
    jstring jCallingPkg = static_cast<jstring>(env->CallObjectMethod(parcel, gParcelReadString));
    std::string callingPkg = jstringToStd(env, jCallingPkg);
    if (jCallingPkg) env->DeleteLocalRef(jCallingPkg);

    const std::string targetPkg = resolveTargetPkg();

    if (env->ExceptionCheck() || callingPkg == targetPkg) {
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

    if (isInstallIntent(env, intent, targetPkg) && !env->ExceptionCheck()) {
        jstring jTargetPkg = env->NewStringUTF(targetPkg.c_str());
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
            LOGI("Redirected package install Intent from %s to %s",
                 callingPkg.c_str(), targetPkg.c_str());
        }
    }

    env->ExceptionClear();
    env->DeleteLocalRef(intent);
    env->CallVoidMethod(parcel, gParcelSetDataPosition, origPos);
    env->DeleteLocalRef(parcel);
}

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
        std::memcpy(&gPatchedJniTable, env->functions, sizeof(JNINativeInterface));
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
    FILE *fp = std::fopen("/proc/self/maps", "r");
    if (!fp) return false;
    char line[512];
    while (std::fgets(line, sizeof(line), fp)) {
        if (std::strstr(line, targetName) != nullptr) {
            unsigned long start, end, offset, inode;
            unsigned int devMajor, devMinor;
            if (std::sscanf(line, "%lx-%lx %*4s %lx %x:%x %lu",
                            &start, &end, &offset, &devMajor, &devMinor, &inode) == 6) {
                if (inode != 0) {
                    *outDev = makedev(devMajor, devMinor);
                    *outInode = static_cast<ino_t>(inode);
                    std::fclose(fp);
                    return true;
                }
            }
        }
    }
    std::fclose(fp);
    return false;
}

class MPliteInstallerModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
        env->GetJavaVM(&gVm);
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
        // Log BEFORE hooking: when this path ever crashes a boot, the last line
        // in logcat says exactly how far it got.
        if (access("/data/adb/mplite_hook_experimental", F_OK) != 0) {
            LOGI("MPlite installer hook inert: /data/adb/mplite_hook_experimental absent");
            return;
        }
        LOGI("MPlite installer hook experimental flag present, continuing");

        if (!initJniCache(env)) {
            LOGE("Failed to initialize JNI cache in system_server");
            return;
        }

        dev_t dev = 0;
        ino_t inode = 0;
        if (!findLibDeviceAndInode("libandroid_runtime.so", &dev, &inode)) {
            LOGE("Could not locate libandroid_runtime.so in /proc/self/maps");
            return;
        }

        LOGI("Registering getJNIEnv PLT hook (dev=%llu ino=%llu)",
             static_cast<unsigned long long>(dev), static_cast<unsigned long long>(inode));
        api->pltHookRegister(dev, inode, "_ZN7android14AndroidRuntime9getJNIEnvEv",
                             reinterpret_cast<void *>(hookedGetJNIEnv),
                             reinterpret_cast<void **>(&origGetJNIEnv));
        if (api->pltHookCommit()) {
            gHooksReady = true;
            LOGI("MPlite system_server installer hook armed successfully");
        } else {
            LOGE("pltHookCommit failed for libandroid_runtime.so");
        }
    }

private:
    zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
};

} // namespace

REGISTER_ZYGISK_MODULE(MPliteInstallerModule)
