#include <jni.h>
#include <dlfcn.h>
#include <limits.h>
#include <sys/stat.h>
#include <string>

namespace {

const int kInvalidPath = 1;
const int kLoadFailed = 2;

// Bits are mirrored by Gl4esProbeBridge. Keep both lists in sync.
const char* const kSymbols[] = {
    "glGetString", "glClearColor", "glClear", "glViewport", "glGenTextures",
    "glDeleteTextures", "glTexImage2D", "glBindTexture", "glBegin", "glEnd"
};
const int kSymbolCount = static_cast<int>(sizeof(kSymbols) / sizeof(kSymbols[0]));

bool asciiPath(JNIEnv* env, jstring value, std::string* out) {
    if (value == nullptr || out == nullptr) return false;
    const jsize length = env->GetStringLength(value);
    out->clear();
    out->reserve(static_cast<std::string::size_type>(length));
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

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_br_com_nexuslauncher_graphics_Gl4esProbeBridge_nativeProbe(
        JNIEnv* env, jclass, jstring java_path) {
    std::string path;
    if (!asciiPath(env, java_path, &path)) return -kInvalidPath;

    char resolved[PATH_MAX];
    if (realpath(path.c_str(), resolved) == nullptr || path != resolved) return -kInvalidPath;

    const std::string::size_type slash = path.find_last_of('/');
    const std::string basename = slash == std::string::npos ? path : path.substr(slash + 1);
    if (basename != "libgl4es_114.so") return -kInvalidPath;

    // dlopen runs ELF constructors; the target is the library packaged inside
    // the app (trusted packaging), never a user-supplied artifact.
    void* library = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) return -kLoadFailed;

    // No GL function is called here: without a current EGL context that is
    // undefined behavior. This probe only confirms that the required entry
    // points exist and resolve into this exact file (inode check, same idea
    // as the JVM library probe).
    jlong mask = 0;
    for (int index = 0; index < kSymbolCount; ++index) {
        void* symbol = dlsym(library, kSymbols[index]);
        if (symbol == nullptr) continue;
        Dl_info owner;
        if (dladdr(symbol, &owner) == 0 || owner.dli_fname == nullptr) continue;
        struct stat ownerInfo;
        struct stat probedInfo;
        if (stat(owner.dli_fname, &ownerInfo) != 0) continue;
        if (stat(path.c_str(), &probedInfo) != 0) continue;
        if (ownerInfo.st_dev == probedInfo.st_dev && ownerInfo.st_ino == probedInfo.st_ino) {
            mask |= static_cast<jlong>(1) << index;
        }
    }
    dlclose(library);
    return mask;
}
