#include <jni.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <limits.h>
#include <stdlib.h>
#include <string>

namespace {

typedef void* (*OpenAlOpenDevice)(const char*);
typedef unsigned char (*OpenAlCloseDevice)(void*);

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_br_com_nexuslauncher_runtime_OpenALRuntime_nativeProbeDevice(
        JNIEnv* env, jclass, jstring java_path) {
    if (java_path == nullptr) return JNI_FALSE;
    const char* raw = env->GetStringUTFChars(java_path, nullptr);
    if (raw == nullptr) return JNI_FALSE;
    std::string path(raw);
    env->ReleaseStringUTFChars(java_path, raw);

    char resolved[PATH_MAX];
    if (realpath(path.c_str(), resolved) == nullptr || path != resolved
            || path.substr(path.find_last_of('/') + 1) != "libopenal.so") {
        return JNI_FALSE;
    }
    struct stat info;
    if (stat(resolved, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size <= 0) {
        return JNI_FALSE;
    }

    void* library = dlopen(resolved, RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) return JNI_FALSE;
    OpenAlOpenDevice openDevice = reinterpret_cast<OpenAlOpenDevice>(dlsym(library, "alcOpenDevice"));
    OpenAlCloseDevice closeDevice = reinterpret_cast<OpenAlCloseDevice>(dlsym(library, "alcCloseDevice"));
    if (openDevice == nullptr || closeDevice == nullptr) {
        dlclose(library);
        return JNI_FALSE;
    }

    void* device = openDevice(nullptr);
    if (device == nullptr) {
        dlclose(library);
        return JNI_FALSE;
    }
    const unsigned char closed = closeDevice(device);
    dlclose(library);
    return closed ? JNI_TRUE : JNI_FALSE;
}
