#include <jni.h>
#include <dlfcn.h>
#if defined(__ANDROID__)
#include <android/dlext.h>
#endif
#include <limits.h>
#include <cerrno>
#include <sys/stat.h>
#include <unistd.h>
#include <atomic>
#include <cstring>
#include <cstdio>
#include <limits>
#include <string>
#include <vector>

namespace {

const int kInvalidInput = 1;
const int kLoadFailed = 2;
const int kMissingJliLaunch = 3;
const int kAlreadyLaunched = 5;
const int kInternal = 6;
const int kMaximumArguments = 256;
const int kMaximumArgumentBytes = 65536;
std::atomic<bool> g_launch_claimed(false);

jlong errorResult(int code) {
    return static_cast<jlong>(std::numeric_limits<jlong>::min()) + code;
}

bool stringToAscii(JNIEnv* env, jstring value, std::string* out) {
    if (value == nullptr || out == nullptr) return false;
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return false;
    out->clear();
    out->reserve(static_cast<size_t>(length));
    bool valid = true;
    for (jsize i = 0; i < length; ++i) {
        if (chars[i] == 0 || chars[i] > 0x7f) { valid = false; break; }
        out->push_back(static_cast<char>(chars[i]));
    }
    env->ReleaseStringChars(value, chars);
    return valid && !out->empty();
}

bool appendUtf8(JNIEnv* env, jstring item, std::vector<char>* output) {
    if (item == nullptr || output == nullptr) return false;
    const jsize length = env->GetStringLength(item);
    const jchar* chars = env->GetStringChars(item, nullptr);
    if (chars == nullptr) return false;
    bool valid = true;
    for (jsize i = 0; i < length && valid; ++i) {
        uint32_t code = chars[i];
        if (code == 0) { valid = false; break; }
        if (code >= 0xd800 && code <= 0xdbff) {
            if (i + 1 >= length || chars[i + 1] < 0xdc00 || chars[i + 1] > 0xdfff) {
                valid = false; break;
            }
            code = 0x10000 + ((code - 0xd800) << 10) + (chars[++i] - 0xdc00);
        } else if (code >= 0xdc00 && code <= 0xdfff) {
            valid = false; break;
        }
        if (code <= 0x7f) output->push_back(static_cast<char>(code));
        else if (code <= 0x7ff) {
            output->push_back(static_cast<char>(0xc0 | (code >> 6)));
            output->push_back(static_cast<char>(0x80 | (code & 0x3f)));
        } else if (code <= 0xffff) {
            output->push_back(static_cast<char>(0xe0 | (code >> 12)));
            output->push_back(static_cast<char>(0x80 | ((code >> 6) & 0x3f)));
            output->push_back(static_cast<char>(0x80 | (code & 0x3f)));
        } else {
            output->push_back(static_cast<char>(0xf0 | (code >> 18)));
            output->push_back(static_cast<char>(0x80 | ((code >> 12) & 0x3f)));
            output->push_back(static_cast<char>(0x80 | ((code >> 6) & 0x3f)));
            output->push_back(static_cast<char>(0x80 | (code & 0x3f)));
        }
    }
    env->ReleaseStringChars(item, chars);
    return valid;
}

bool symbolBelongsToFile(void* library, const char* name, const struct stat& verified,
        void** result) {
    void* symbol = dlsym(library, name);
    if (symbol == nullptr) return false;
    Dl_info owner_info;
    if (dladdr(symbol, &owner_info) == 0 || owner_info.dli_fname == nullptr) return false;
    struct stat owner;
    if (stat(owner_info.dli_fname, &owner) != 0 || owner.st_dev != verified.st_dev
            || owner.st_ino != verified.st_ino) return false;
    if (result != nullptr) *result = symbol;
    return true;
}

struct LibraryCloser {
    void operator()(void* library) const { if (library != nullptr) dlclose(library); }
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_br_com_nexuslauncher_runtime_JliLaunchBridge_nativeLaunch(
        JNIEnv* env, jclass, jstring java_path, jobject java_file_descriptor, jobjectArray java_argv) {
    try {
        if (java_file_descriptor == nullptr || java_argv == nullptr) return errorResult(kInvalidInput);
        std::string path;
        if (!stringToAscii(env, java_path, &path)) return errorResult(kInvalidInput);
        char resolved[PATH_MAX];
        if (realpath(path.c_str(), resolved) == nullptr || path != resolved
                || path.substr(path.find_last_of('/') + 1) != "libjli.so") {
            return errorResult(kInvalidInput);
        }

        jclass descriptor_class = env->GetObjectClass(java_file_descriptor);
        if (descriptor_class == nullptr) return errorResult(kInvalidInput);
#if defined(__ANDROID__)
        jfieldID field = env->GetFieldID(descriptor_class, "descriptor", "I");
#else
        jfieldID field = env->GetFieldID(descriptor_class, "fd", "I");
#endif
        if (field == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return errorResult(kInvalidInput);
        }
        const jint fd = env->GetIntField(java_file_descriptor, field);
        if (env->ExceptionCheck() || fd < 0) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return errorResult(kInvalidInput);
        }
        struct stat verified;
        if (fstat(fd, &verified) != 0 || !S_ISREG(verified.st_mode) || verified.st_size <= 0) {
            return errorResult(kInvalidInput);
        }

        const jsize argc = env->GetArrayLength(java_argv);
        if (argc < 1 || argc > kMaximumArguments) return errorResult(kInvalidInput);
        std::vector<std::vector<char> > storage;
        storage.reserve(static_cast<size_t>(argc));
        size_t total = 0;
        for (jsize i = 0; i < argc; ++i) {
            jstring item = static_cast<jstring>(env->GetObjectArrayElement(java_argv, i));
            if (item == nullptr) return errorResult(kInvalidInput);
            std::vector<char> value;
            if (!appendUtf8(env, item, &value)) {
                env->DeleteLocalRef(item);
                return errorResult(kInvalidInput);
            }
            if ((i == 0 && value.empty()) || total + value.size() > kMaximumArgumentBytes) {
                env->DeleteLocalRef(item);
                return errorResult(kInvalidInput);
            }
            total += value.size();
            value.push_back(static_cast<char>(0));
            storage.push_back(value);
            env->DeleteLocalRef(item);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return errorResult(kInternal);
        }

#if defined(__ANDROID__)
        android_dlextinfo extinfo = {};
        extinfo.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
        extinfo.library_fd = fd;
        void* library = android_dlopen_ext(path.c_str(), RTLD_NOW | RTLD_LOCAL, &extinfo);
#else
        char fd_path[64];
        const int written = snprintf(fd_path, sizeof(fd_path), "/proc/self/fd/%d", fd);
        if (written <= 0 || static_cast<size_t>(written) >= sizeof(fd_path)) return errorResult(kInternal);
        void* library = dlopen(fd_path, RTLD_NOW | RTLD_LOCAL);
#endif
        if (library == nullptr) return errorResult(kLoadFailed);
        void* raw_symbol = nullptr;
        if (!symbolBelongsToFile(library, "JLI_Launch", verified, &raw_symbol)) {
            dlclose(library);
            return errorResult(kMissingJliLaunch);
        }
        if (g_launch_claimed.exchange(true)) {
            dlclose(library);
            return errorResult(kAlreadyLaunched);
        }

        typedef jint (*JliLaunchFunction)(jint, char**, jint, const char**, jint,
                const char**, const char*, const char*, const char*, const char*, jboolean,
                jboolean, jboolean, jint);
        JliLaunchFunction launch = reinterpret_cast<JliLaunchFunction>(raw_symbol);
        std::vector<char*> argv;
        argv.reserve(storage.size() + 1);
        for (size_t i = 0; i < storage.size(); ++i) argv.push_back(storage[i].data());
        argv.push_back(nullptr);

        // JLI_Launch may call exit() or terminate its process. Production calls are accepted only
        // by the dedicated Android service process. Keep libjli mapped until that process exits.
        const jint result = launch(static_cast<jint>(storage.size()), argv.data(), 0, nullptr, 0,
                nullptr, "", "", "java", "java", JNI_FALSE, JNI_FALSE, JNI_FALSE, 0);
        (void) library;  // Intentionally retained: unloading libjli after a return is unsafe.
        return static_cast<jlong>(result);
    } catch (...) {
        return errorResult(kInternal);
    }
}


extern "C" JNIEXPORT jint JNICALL
Java_br_com_nexuslauncher_runtime_JliLaunchBridge_nativeChangeWorkingDirectory(
        JNIEnv* env, jclass, jstring java_path) {
    if (java_path == nullptr) return EINVAL;
    const jsize utf8_length = env->GetStringUTFLength(java_path);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return EINVAL;
    }
    if (utf8_length <= 0 || utf8_length >= PATH_MAX) return ENAMETOOLONG;
    const char* path = env->GetStringUTFChars(java_path, nullptr);
    if (path == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return ENOMEM;
    }
    const int result = chdir(path);
    const int error = result == 0 ? 0 : errno;
    env->ReleaseStringUTFChars(java_path, path);
    return static_cast<jint>(error);
}
