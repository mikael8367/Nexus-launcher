#include <jni.h>
#include <dlfcn.h>
#if defined(__ANDROID__)
#include <android/dlext.h>
#else
#include <stdio.h>
#endif
#include <limits.h>
#include <sys/stat.h>
#include <atomic>
#include <stdlib.h>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>

namespace {

const int kInvalidLibrary = 1;
const int kLoadFailed = 2;
const int kMissingCreateVm = 3;
const int kMissingDefaultArgs = 4;
const int kInternal = 5;
const int kMissingCreatedVms = 6;

std::mutex g_mutex;
std::unordered_map<jlong, void*> g_libraries;
std::atomic<jlong> g_next_handle(1);

bool toAsciiPath(JNIEnv* env, jstring value, std::string* out) {
    if (value == nullptr || out == nullptr) return false;
    const jsize length = env->GetStringLength(value);
    out->clear();
    out->reserve(static_cast<size_t>(length));
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return false;
    bool valid = true;
    for (jsize i = 0; i < length; ++i) {
        if (chars[i] == 0 || chars[i] > 0x7f) {
            valid = false;
            break;
        }
        out->push_back(static_cast<char>(chars[i]));
    }
    env->ReleaseStringChars(value, chars);
    return valid && !out->empty();
}

bool symbolBelongsToVerifiedFile(void* library, const char* name, const struct stat& verified) {
    void* symbol = dlsym(library, name);
    if (symbol == nullptr) return false;
    Dl_info owner_info;
    if (dladdr(symbol, &owner_info) == 0 || owner_info.dli_fname == nullptr) return false;
    struct stat owner;
    return stat(owner_info.dli_fname, &owner) == 0
            && owner.st_dev == verified.st_dev && owner.st_ino == verified.st_ino;
}

struct LibraryCloser {
    void operator()(void* library) const {
        if (library != nullptr) dlclose(library);
    }
};

}  // namespace


extern "C" JNIEXPORT jint JNICALL
Java_br_com_nexuslauncher_runtime_AndroidJvmLibraryProbe_nativeConfigureLibrarySearchPath(
        JNIEnv* env, jclass, jstring java_path, jint sdk_level) {
    if (java_path == nullptr || sdk_level < 23) return -1;
    const jsize length = env->GetStringLength(java_path);
    const jchar* chars = env->GetStringChars(java_path, nullptr);
    if (chars == nullptr) return -1;
    std::string path;
    path.reserve(static_cast<size_t>(length));
    bool valid = length > 0;
    for (jsize i = 0; i < length; ++i) {
        if (chars[i] == 0 || chars[i] > 0x7f) {
            valid = false;
            break;
        }
        path.push_back(static_cast<char>(chars[i]));
    }
    env->ReleaseStringChars(java_path, chars);
    if (!valid || path.empty() || path.size() > 32768
            || setenv("LD_LIBRARY_PATH", path.c_str(), 1) != 0) {
        return -1;
    }

#if defined(__ANDROID__)
    if (sdk_level >= 24) {
        typedef void (*UpdateLibraryPath)(const char*);
        void* libdl = dlopen("libdl.so", RTLD_NOW | RTLD_LOCAL);
        if (libdl == nullptr) return -2;
        UpdateLibraryPath update = reinterpret_cast<UpdateLibraryPath>(
                dlsym(libdl, "android_update_LD_LIBRARY_PATH"));
        if (update == nullptr) {
            update = reinterpret_cast<UpdateLibraryPath>(
                    dlsym(libdl, "__loader_android_update_LD_LIBRARY_PATH"));
        }
        if (update == nullptr) {
            dlclose(libdl);
            return -2;
        }
        update(path.c_str());
        dlclose(libdl);
    }
#else
    (void) sdk_level;
#endif
    return 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_br_com_nexuslauncher_runtime_AndroidJvmLibraryProbe_nativeOpen(
        JNIEnv* env, jclass, jstring java_path, jobject java_file_descriptor) {
    try {
    std::string path;
    if (!toAsciiPath(env, java_path, &path) || java_file_descriptor == nullptr) {
        return -kInvalidLibrary;
    }

    char resolved[PATH_MAX];
    if (realpath(path.c_str(), resolved) == nullptr || path != resolved) {
        return -kInvalidLibrary;
    }
    const std::string::size_type slash = path.find_last_of('/');
    const std::string basename = slash == std::string::npos ? path : path.substr(slash + 1);
    if (basename != "libjvm.so") return -kInvalidLibrary;

    jclass descriptor_class = env->GetObjectClass(java_file_descriptor);
    if (descriptor_class == nullptr) return -kInvalidLibrary;
#if defined(__ANDROID__)
    jfieldID descriptor_field = env->GetFieldID(descriptor_class, "descriptor", "I");
#else
    jfieldID descriptor_field = env->GetFieldID(descriptor_class, "fd", "I");
#endif
    if (descriptor_field == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return -kInvalidLibrary;
    }
    const jint descriptor = env->GetIntField(java_file_descriptor, descriptor_field);
    if (env->ExceptionCheck() || descriptor < 0) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return -kInvalidLibrary;
    }

    struct stat info;
    if (fstat(descriptor, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size <= 0) {
        return -kInvalidLibrary;
    }

    // Load the exact descriptor Java just hashed, not a second path lookup. On Android this
    // requires API 23+ (the app minSdk); host tests use /proc/self/fd for the same inode pinning.
    // Loading runs constructors and dependency constructors; this probe calls no JNI invocation function.
#if defined(__ANDROID__)
    android_dlextinfo extinfo = {};
    extinfo.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
    extinfo.library_fd = descriptor;
    void* library = android_dlopen_ext(path.c_str(), RTLD_NOW | RTLD_GLOBAL, &extinfo);
#else
    char fd_path[64];
    const int written = snprintf(fd_path, sizeof(fd_path), "/proc/self/fd/%d", descriptor);
    if (written <= 0 || static_cast<size_t>(written) >= sizeof(fd_path)) return -kInternal;
    void* library = dlopen(fd_path, RTLD_NOW | RTLD_LOCAL);
#endif
    if (library == nullptr) return -kLoadFailed;
    std::unique_ptr<void, LibraryCloser> library_guard(library);
    if (!symbolBelongsToVerifiedFile(library, "JNI_CreateJavaVM", info)) {
        return -kMissingCreateVm;
    }
    if (!symbolBelongsToVerifiedFile(library, "JNI_GetDefaultJavaVMInitArgs", info)) {
        return -kMissingDefaultArgs;
    }
    if (!symbolBelongsToVerifiedFile(library, "JNI_GetCreatedJavaVMs", info)) {
        return -kMissingCreatedVms;
    }

    jlong handle = g_next_handle.fetch_add(1);
    if (handle <= 0) return -kInternal;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        const std::pair<std::unordered_map<jlong, void*>::iterator, bool> inserted =
                g_libraries.emplace(handle, library);
        if (!inserted.second) return -kInternal;
    }
    library_guard.release();
    return handle;
    } catch (...) {
        return -kInternal;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_br_com_nexuslauncher_runtime_AndroidJvmLibraryProbe_nativeClose(
        JNIEnv*, jclass, jlong handle) {
    void* library = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        std::unordered_map<jlong, void*>::iterator found = g_libraries.find(handle);
        if (found == g_libraries.end()) return;
        library = found->second;
        g_libraries.erase(found);
    }
    if (library != nullptr) dlclose(library);
}
